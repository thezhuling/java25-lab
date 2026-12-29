package lab.bulk;

import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.data.jdbc.repository.config.AbstractJdbcConfiguration;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Optional: the program chooses the ids. 100 rows, counts only. */
class Assigned {
  @Table("fare_assigned")
  record Doc(@Id Long id, String flightNo) {}

  @Configuration
  static class DataJdbc extends AbstractJdbcConfiguration {
    @Bean
    NamedParameterJdbcOperations operations(DataSource dataSource) {
      return new NamedParameterJdbcTemplate(dataSource);
    }

    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
      return new JdbcTransactionManager(dataSource);
    }
  }

  static DataSource pool;

  static void run() throws Exception {
    System.out.println(
        "\nP9  optional: ids chosen by the program, 100 rows, rewrite on;"
            + " one SELECT per batch comes from the driver, it asks if the session is read only");
    Db.sql(
        "create table lesson_33.fare_assigned (id bigint not null primary key, flight_no"
            + " varchar(8) not null)");
    var options = Map.of("rewriteBatchedStatements", "true");
    // each context closes its pool
    pool = Db.pool(1, options);
    try (var context = Jpa.start(pool)) {
      var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
      var em =
          SharedEntityManagerCreator.createSharedEntityManager(
              context.getBean(EntityManagerFactory.class));
      var rows = context.getBean(Jpa.AssignedRows.class);
      count(
          "JPA persist",
          () -> tx.executeWithoutResult(_ -> ids().forEach(i -> em.persist(Jpa.Assigned.of(i)))));
      count("JPA saveAll", () -> rows.saveAll(ids().mapToObj(Jpa.Assigned::of).toList()));
    }
    pool = Db.pool(1, options);
    try (var context = new AnnotationConfigApplicationContext()) {
      context.registerBean("dataSource", DataSource.class, () -> pool);
      context.register(DataJdbc.class);
      context.refresh();
      var template = context.getBean(JdbcAggregateTemplate.class);
      var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
      List<Doc> docs = ids().mapToObj(i -> new Doc(i, "F" + i)).toList();
      count("Data JDBC save", () -> tx.executeWithoutResult(_ -> docs.forEach(template::save)));
      count("Data JDBC insertAll", () -> tx.executeWithoutResult(_ -> template.insertAll(docs)));
      Runnable upsert = () -> tx.executeWithoutResult(_ -> docs.forEach(template::upsert));
      count("Data JDBC upsert", upsert);
      count(
          "Data JDBC upsert, twice",
          () -> {
            upsert.run();
            upsert.run();
          });
    }
  }

  static LongStream ids() {
    return LongStream.rangeClosed(1, 100);
  }

  static void count(String name, Runnable write) throws Exception {
    Db.sql("truncate table lesson_33.fare_assigned");
    var before = Db.sent(pool, 1, false);
    String error = "no exception";
    try {
      write.run();
    } catch (RuntimeException e) {
      error = e.getClass().getSimpleName();
    }
    var sent = Db.sent(pool, 1, true).minus(before);
    System.out.printf(
        "    %-24s %3s rows written, %s; %d SELECT, %d INSERT, %d commands%n",
        name,
        Db.value("select count(*) from lesson_33.fare_assigned"),
        error,
        sent.selects(),
        sent.inserts(),
        sent.commands());
  }
}
