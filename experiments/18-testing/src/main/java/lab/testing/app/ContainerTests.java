package lab.testing.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import lab.testing.run.Mysql;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * P6, P7: three classes against a real MySQL, and who owns the container. No URL is configured
 * anywhere.
 */
abstract class ContainerTests {
  static final String DDL = "spring.jpa.hibernate.ddl-auto=create",
      FAST = "spring.datasource.hikari.connection-timeout=1500";
  @Autowired Quotes quotes;
  @Autowired JdbcTemplate jdbc;

  @Test
  void save() {
    var id = quotes.save(new Quote("HKG")).id;
    assertEquals("HKG", quotes.findById(id).orElseThrow().origin);
    assertEquals("8.4", jdbc.queryForObject("SELECT VERSION()", String.class).substring(0, 3));
  }

  /**
   * One container per class. The container is part of the cache key, so this is also one context
   * per class.
   */
  static class Own {
    @Testcontainers
    @SpringBootTest(properties = DDL)
    static class T1 extends ContainerTests {
      @Container @ServiceConnection static MySQLContainer db = Mysql.create();
    }

    @Testcontainers
    @SpringBootTest(properties = DDL)
    static class T2 extends ContainerTests {
      @Container @ServiceConnection static MySQLContainer db = Mysql.create();
    }

    @Testcontainers
    @SpringBootTest(properties = DDL)
    static class T3 extends ContainerTests {
      @Container @ServiceConnection static MySQLContainer db = Mysql.create();
    }
  }

  /** One container for the JVM: started once, never stopped by a test class. */
  abstract static class Singleton extends ContainerTests {
    @ServiceConnection static final MySQLContainer db = Mysql.create();

    static {
      db.start();
    }
  }

  static class SharedDb {
    @SpringBootTest(properties = {DDL, "lab.n=1"})
    static class T1 extends Singleton {}

    @SpringBootTest(properties = {DDL, "lab.n=2"})
    static class T2 extends Singleton {}

    @SpringBootTest(properties = {DDL, "lab.n=3"})
    static class T3 extends Singleton {}
  }

  /**
   * The trap: JUnit stops the container after each class, Spring keeps the context that points to
   * it.
   */
  @Testcontainers
  abstract static class StoppedTooEarly extends ContainerTests {
    @Container @ServiceConnection static MySQLContainer db = Mysql.create();
  }

  static class Trap {
    @SpringBootTest(properties = {DDL, FAST})
    static class T1 extends StoppedTooEarly {}

    @SpringBootTest(properties = {DDL, FAST})
    static class T2 extends StoppedTooEarly {}
  }

  /** The way out: the container is a bean, so it lives exactly as long as the context. */
  static class Fixed {
    @SpringBootTest(properties = {DDL, FAST})
    @Import(ContainerConfig.class)
    static class T1 extends ContainerTests {}

    @SpringBootTest(properties = {DDL, FAST})
    @Import(ContainerConfig.class)
    static class T2 extends ContainerTests {}
  }
}

/**
 * Top level on purpose: nested in ContainerTests it is picked up by every test class that extends
 * ContainerTests.
 */
@TestConfiguration(proxyBeanMethods = false)
class ContainerConfig {
  @Bean
  @ServiceConnection
  MySQLContainer db() {
    return Mysql.create();
  }
}
