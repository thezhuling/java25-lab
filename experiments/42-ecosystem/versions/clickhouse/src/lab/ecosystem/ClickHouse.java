package lab.ecosystem;

import static lab.ecosystem.Report.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The driver behind HikariCP and JdbcClient, configured with spring.datasource.* only. */
@SpringBootApplication
public class ClickHouse {
  record Row(long id, String route, BigDecimal price, LocalDateTime at) {}

  public static void main(String[] args) {
    var context =
        SpringApplication.run(
            ClickHouse.class,
            "--spring.datasource.url=jdbc:clickhouse://127.0.0.1:"
                + System.getenv("CLICKHOUSE_PORT")
                + "/default"
                + (args.length > 0 ? "?" + args[0] : ""),
            "--spring.datasource.username=lab",
            "--spring.datasource.password=" + System.getenv("CLICKHOUSE_PASSWORD"));
    try (context) {
      var jdbc = context.getBean(JdbcClient.class);
      if (args.length > 0) {
        info("P9", "transaction again with " + args[0], () -> rollBack(context, jdbc));
        return;
      }
      var template = context.getBean(JdbcTemplate.class);
      info(
          "P9",
          "pool, driver, server",
          () -> {
            try (var c = context.getBean(DataSource.class).getConnection()) {
              var meta = c.getMetaData();
              return context.getBean(DataSource.class).getClass().getSimpleName()
                  + ", "
                  + meta.getDriverVersion()
                  + ", "
                  + meta.getDatabaseProductVersion();
            }
          });
      need(
          "P9",
          "create a MergeTree table",
          () ->
              jdbc.sql(
                      """
                      create table fares (id UInt64, route String, price Decimal(10, 2),
                        at DateTime64(3), zoned DateTime64(3, 'Asia/Shanghai'),
                        note Nullable(String)) engine = MergeTree order by id
                      """)
                  .update(),
          x -> true);
      var at = LocalDateTime.of(2027, 3, 1, 8, 30, 15, 123_000_000);
      need(
          "P9",
          "batchUpdate, 2000 rows",
          () -> {
            template.batchUpdate(
                "insert into fares (id, route, price, at, zoned, note) values (?, ?, ?, ?, ?, ?)",
                IntStream.range(0, 2000)
                    .mapToObj(i ->
                        new Object[] {
                          (long) i, "HKG-TPE", new BigDecimal("980.50"), at, at, i == 0 ? null : "n"
                        })
                    .toList());
            return jdbc.sql("select count() from fares").query(Long.class).single();
          },
          x -> x.equals(2000L));
      need(
          "P9",
          "one batch is one part, not 2000",
          () ->
              jdbc.sql(
                      "select count() from system.parts"
                          + " where table = 'fares' and database = currentDatabase()")
                  .query(Long.class)
                  .single(),
          x -> (long) x < 10);
      need(
          "P9",
          "named parameters, a record as the row type, column with a time zone",
          () ->
              jdbc.sql(
                      "select id, route, price, zoned as at from fares where id = :id and route in (:r)")
                  .param("id", 1999)
                  .param("r", List.of("HKG-TPE", "HKG-NRT"))
                  .query(Row.class)
                  .single(),
          x -> x.equals(new Row(1999, "HKG-TPE", new BigDecimal("980.50"), at)));
      info(
          "",
          "08:30 written, column without a time zone (JVM and server differ by 8 hours)",
          () ->
              "stored as "
                  + jdbc.sql("select toString(at) from fares where id = 1")
                      .query(String.class)
                      .single()
                  + ", read as "
                  + jdbc.sql("select at from fares where id = 1")
                      .query((rs, n) -> rs.getObject(1, LocalDateTime.class))
                      .single()
                  + ", with a time zone in the column stored as "
                  + jdbc.sql("select toString(zoned) from fares where id = 1")
                      .query(String.class)
                      .single());
      need(
          "P9",
          "null comes back as null",
          () ->
              jdbc.sql("select note from fares where id = 0")
                  .query((rs, n) -> String.valueOf(rs.getString(1)))
                  .single(),
          x -> x.equals("null"));
      control(
          "P9",
          "a query with an error reaches Spring's exceptions",
          () -> thrown(() -> jdbc.sql("select nothing from fares").query(String.class).list()),
          x -> !x.toString().startsWith("nothing thrown"));
      info("P9", "insert one row in a transaction, then roll back", () -> rollBack(context, jdbc));
    }
  }

  private static String rollBack(ConfigurableApplicationContext context, JdbcClient jdbc) {
    var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    var outcome =
        thrown(() ->
            transactions.execute(status -> {
              jdbc.sql("insert into fares (id, route) values (9999, 'X')").update();
              status.setRollbackOnly();
              return "rolled back";
            }));
    var left = jdbc.sql("select count() from fares where id = 9999").query(Long.class).single();
    return outcome + "; rows left " + left;
  }
}
