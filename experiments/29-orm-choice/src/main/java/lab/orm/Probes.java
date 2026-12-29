package lab.orm;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lab.orm.client.ClientApp;
import lab.orm.model.Rule;
import lab.orm.mybatis.MybatisApp;
import lab.orm.probe.DataJdbcProbes;
import lab.orm.probe.JpaProbes;
import lab.orm.probe.MybatisProbes;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Each probe starts the application of its version plus one class with a mistake, and then calls
 * it.
 */
class Probes {
  record Probe(Class<?> app, Class<?> extra, Consumer<ApplicationContext> call) {}

  static final Map<String, Probe> ALL =
      Map.of(
          "jpql",
              new Probe(
                  null,
                  JpaProbes.Jpql.class,
                  c -> c.getBean(JpaProbes.JpqlRepository.class).fares()),
          "jpa-name",
              new Probe(
                  null,
                  JpaProbes.Name.class,
                  c -> c.getBean(JpaProbes.NameRepository.class).findByFare(BigDecimal.ONE)),
          "jpa-native",
              new Probe(
                  null,
                  JpaProbes.Native.class,
                  c -> c.getBean(JpaProbes.NativeRepository.class).fares()),
          "jdbc-query",
              new Probe(
                  null,
                  DataJdbcProbes.Sql.class,
                  c -> c.getBean(DataJdbcProbes.SqlRepository.class).fares()),
          "jdbc-name",
              new Probe(
                  null,
                  DataJdbcProbes.Name.class,
                  c -> c.getBean(DataJdbcProbes.NameRepository.class).findByFare(BigDecimal.ONE)),
          "client",
              new Probe(
                  ClientApp.class,
                  null,
                  c ->
                      c.getBean(JdbcClient.class)
                          .sql("select fare from quote_offer")
                          .query(BigDecimal.class)
                          .list()),
          "mybatis",
              new Probe(
                  MybatisApp.class,
                  MybatisProbes.Column.class,
                  c -> c.getBean(MybatisProbes.ColumnMapper.class).fares()),
          "mybatis-key",
              new Probe(
                  MybatisApp.class,
                  MybatisProbes.Column.class,
                  c ->
                      c.getBean(MybatisProbes.ColumnMapper.class)
                          .insert(new Rule(null, "alpha", "CX", BigDecimal.ONE, true))),
          "plain-jpa",
              new Probe(
                  null,
                  JpaProbes.Plain.class,
                  c -> c.getBean(JpaProbes.PlainRepository.class).findById(1L)),
          "plain-jdbc",
              new Probe(
                  null,
                  DataJdbcProbes.Plain.class,
                  c -> c.getBean(DataJdbcProbes.PlainRepository.class).findById(1L)));
  static final List<String> NAMES =
      List.of(
          "jpql",
          "jpa-name",
          "jpa-native",
          "jdbc-query",
          "jdbc-name",
          "client",
          "mybatis",
          "mybatis-key",
          "plain-jpa",
          "plain-jdbc");
  static final Map<String, String> LABELS =
      Map.of(
          "jpql",
          "P9 JPA, @Query with JPQL",
          "jpa-name",
          "P9 JPA, method name",
          "jpa-native",
          "P9 JPA, native SQL",
          "jdbc-query",
          "P9 Data JDBC, @Query",
          "jdbc-name",
          "P9 Data JDBC, method name",
          "client",
          "P9 JdbcClient",
          "mybatis",
          "P9 MyBatis",
          "mybatis-key",
          "P1 MyBatis, generated key into a record",
          "plain-jpa",
          "P5 JPA, findById as inherited",
          "plain-jdbc",
          "P5 Data JDBC, findById as inherited");

  static void serve(String url) {
    Child.answer("ready");
    ConfigurableApplicationContext context = null;
    Probe probe = null;
    String failed = null;
    for (String line; (line = IO.readln()) != null; ) {
      if (line.startsWith("open ")) {
        if (context != null) context.close();
        context = null;
        failed = null;
        probe = ALL.get(line.substring(5));
        try {
          var sources =
              Stream.of(probe.app, probe.extra).filter(Objects::nonNull).toArray(Class<?>[]::new);
          // one connection, so that nothing else is sent while the commands are counted
          context =
              new SpringApplicationBuilder(sources)
                  .run(
                      "--spring.datasource.url=" + url,
                      "--spring.datasource.hikari.maximum-pool-size=1",
                      "--logging.level.root=off");
          if (line.contains("plain")) probe.call.accept(context);
        } catch (Exception e) {
          failed = "the application does not start: " + reason(e);
        }
        Child.answer("opened");
      } else {
        String result = failed;
        if (result == null)
          try {
            probe.call.accept(context);
            result = "starts, the call works";
          } catch (Exception e) {
            result = "starts, the first call fails: " + reason(e);
          }
        Child.answer(result);
      }
    }
    if (context != null) context.close();
  }

  static String reason(Exception e) {
    var root = NestedExceptionUtils.getMostSpecificCause(e);
    return root.getClass().getSimpleName()
        + ": "
        + String.valueOf(root.getMessage()).replaceAll("\\s+", " ");
  }
}
