package lab.pool;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;

/** P9: runs once with HikariCP 4.0.3 and once with 7.1.0. */
public class Versions {
  public static void main(String[] args) throws Exception {
    var c = new HikariConfig();
    c.setJdbcUrl(Db.MYSQL);
    c.validate(); // fills in minimumIdle
    System.out.printf(
        "P9 %s defaults in ms: connectionTimeout %d, validationTimeout %d, idleTimeout %d,"
            + " maxLifetime %d, keepaliveTime %d; maximumPoolSize %d, minimumIdle %d%n",
        args[0],
        c.getConnectionTimeout(),
        c.getValidationTimeout(),
        c.getIdleTimeout(),
        c.getMaxLifetime(),
        c.getKeepaliveTime(),
        c.getMaximumPoolSize(),
        c.getMinimumIdle());
    try (var pool = new HikariDataSource(Child.config(1, ""))) {
      long before = Lifetimes.id(pool);
      var error = "no error";
      try (var connection = pool.getConnection();
          var s = connection.createStatement()) {
        s.setQueryTimeout(1);
        s.executeQuery("select sleep(3)");
      } catch (SQLException e) {
        error = e.getClass().getSimpleName();
      }
      System.out.printf(
          "P9 %s after setQueryTimeout(1) and a query of 3 s: %s, the next borrower gets %s"
              + " physical connection%n",
          args[0], error, before == Lifetimes.id(pool) ? "the same" : "another");
    }
  }
}
