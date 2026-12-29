package lab.pool;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * P8: the server closes a connection after 2 s without a command. Only the sessions of this program
 * get that value.
 */
public class Lifetimes {
  public static void main(String[] args) throws Exception {
    try (var pool = new HikariDataSource(Child.config(1, "&sessionVariables=wait_timeout=2"))) {
      long before = id(pool);
      Thread.sleep(3000);
      long t = System.nanoTime();
      long after = id(pool);
      System.out.printf(
          "P8 idle in the pool for 3 s: borrowed without an error after %.0f ms, %s physical"
              + " connection%n",
          (System.nanoTime() - t) / 1e6, before == after ? "the same" : "another");
      try (var c = pool.getConnection()) {
        id(c);
        Thread.sleep(3000);
        System.out.println("P8 borrowed, then idle for 3 s: the query works, connection " + id(c));
      } catch (SQLException e) {
        System.out.println(
            "P8 borrowed, then idle for 3 s: "
                + e.getClass().getSimpleName()
                + ", SQL state "
                + e.getSQLState());
      }
    }
  }

  static long id(HikariDataSource pool) throws SQLException {
    try (var c = pool.getConnection()) {
      return id(c);
    }
  }

  static long id(Connection c) throws SQLException {
    try (var s = c.createStatement();
        var r = s.executeQuery("select connection_id()")) {
      r.next();
      return r.getLong(1);
    }
  }
}
