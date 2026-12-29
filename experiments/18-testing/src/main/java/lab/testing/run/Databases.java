package lab.testing.run;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** P8, P9: the same statements against H2 in MySQL mode and against MySQL 8.4. */
class Databases {
  interface Case {
    Object run(JdbcTemplate jdbc, DataSource db) throws Exception;
  }

  static final Map<String, Case> cases = new LinkedHashMap<>();

  static void run() throws Exception {
    define();
    // the URL recommended in the H2 manual for MySQL users
    var h2 =
        new DriverManagerDataSource(
            "jdbc:h2:mem:lab;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
            "sa",
            "");
    var container = Mysql.create();
    container.start();
    var info = container.getCurrentContainerInfo();
    Report.line(
        "-- container "
            + container.getDockerImageName()
            + ", name "
            + info.getName().substring(1)
            + ", port "
            + container.getMappedPort(3306)
            + ", memory limit "
            + (info.getHostConfig().getMemory() >> 20)
            + " MB");
    var mysql =
        new DriverManagerDataSource(
            container.getJdbcUrl(), container.getUsername(), container.getPassword());
    cases.forEach((name, body) -> {
      var a = attempt(body, h2);
      var b = attempt(body, mysql);
      Report.line(name);
      Report.line("     H2     " + a);
      Report.line("     MySQL  " + b);
    });
    mysqlOnly(mysql);
    var plain = new DriverManagerDataSource("jdbc:h2:mem:plain;DB_CLOSE_DELAY=-1", "sa", "");
    Report.line(
        "--   H2 without MODE=MySQL, which is what @DataJpaTest puts in place of the real database:"
            + " a DATETIME column");
    Report.line(
        "     H2     "
            + attempt(
                (jdbc, _) -> {
                  jdbc.execute("CREATE TABLE flight (depart_at DATETIME NOT NULL)");
                  return "ok";
                },
                plain));
  }

  static String attempt(Case body, DataSource db) {
    try {
      return String.valueOf(body.run(new JdbcTemplate(db), db));
    } catch (Exception e) {
      return "ERROR " + describe(e);
    }
  }

  static String describe(Throwable e) {
    var root = NestedExceptionUtils.getMostSpecificCause(e);
    var code =
        root instanceof java.sql.SQLException s
            ? " (" + s.getErrorCode() + ", " + s.getSQLState() + ")"
            : "";
    var text = String.valueOf(root.getMessage()).replaceAll("\\s+", " ");
    return e.getClass().getSimpleName()
        + code
        + ": "
        + text.substring(0, Math.min(90, text.length()));
  }

  static void define() {
    cases.put(
        "P8.1 unique key, 'ABC' then 'abc'",
        (jdbc, _) -> {
          jdbc.execute(
              "CREATE TABLE coupon (id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(16) NOT"
                  + " NULL, UNIQUE KEY uk_code (code))");
          jdbc.update("INSERT INTO coupon (code) VALUES ('ABC')");
          int found =
              jdbc.queryForObject("SELECT COUNT(*) FROM coupon WHERE code = 'abc'", Integer.class);
          try {
            jdbc.update("INSERT INTO coupon (code) VALUES ('abc')");
            return "WHERE code = 'abc' finds " + found + " row, both inserted";
          } catch (DataAccessException e) {
            return "WHERE code = 'abc' finds " + found + " row, second insert " + describe(e);
          }
        });
    cases.put(
        "P8.2 one transaction reads twice, somebody else commits in between",
        (jdbc, db) -> {
          jdbc.execute("CREATE TABLE stock (id INT PRIMARY KEY, seats INT)");
          jdbc.update("INSERT INTO stock VALUES (1, 9)");
          try (var mine = db.getConnection()) {
            int level = mine.getTransactionIsolation();
            mine.setAutoCommit(false);
            int before = seats(mine);
            jdbc.update("UPDATE stock SET seats = 0 WHERE id = 1");
            int after = seats(mine);
            mine.commit();
            return "default isolation "
                + (level == Connection.TRANSACTION_REPEATABLE_READ
                    ? "REPEATABLE_READ"
                    : level == Connection.TRANSACTION_READ_COMMITTED ? "READ_COMMITTED" : level)
                + ", first "
                + before
                + ", then "
                + after;
          }
        });
    cases.put(
        "P8.3 two transactions: SELECT ... FOR UPDATE finds nothing, then both insert their own"
            + " row",
        (jdbc, db) -> {
          jdbc.execute("CREATE TABLE booking (id INT PRIMARY KEY)");
          var barrier = new CyclicBarrier(2);
          var results = new ArrayList<Future<String>>();
          try (var executor = Executors.newFixedThreadPool(2)) {
            for (int id : new int[] {10, 11})
              results.add(
                  executor.submit(() -> {
                    try (var c = db.getConnection()) {
                      var tx = new JdbcTemplate(new SingleConnectionDataSource(c, true));
                      c.setAutoCommit(false);
                      tx.queryForList("SELECT id FROM booking WHERE id = " + id + " FOR UPDATE");
                      barrier.await();
                      try {
                        tx.update("INSERT INTO booking VALUES (" + id + ")");
                        c.commit();
                        return "ok";
                      } catch (DataAccessException e) {
                        c.rollback();
                        return describe(e);
                      }
                    }
                  }));
            var sorted = new ArrayList<String>();
            for (var r : results) sorted.add(r.get());
            sorted.sort(null);
            return String.join(" | ", sorted);
          }
        });
    cases.put(
        "P8.4 21:59:59.600 written to a DATETIME column",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE flight (depart_at DATETIME NOT NULL)");
          jdbc.update(
              "INSERT INTO flight VALUES (?)",
              Timestamp.valueOf(LocalDateTime.of(2027, 3, 1, 21, 59, 59, 600_000_000)));
          return jdbc.queryForObject("SELECT depart_at FROM flight", Timestamp.class);
        });
    cases.put(
        "P8.5 the year 2040 in a TIMESTAMP column",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE validity (until_at TIMESTAMP NULL)");
          jdbc.update("INSERT INTO validity VALUES ('2040-01-01 00:00:00')");
          return jdbc.queryForObject("SELECT until_at FROM validity", Timestamp.class);
        });
    cases.put("P8.6 SELECT 1/2", (jdbc, _) -> jdbc.queryForObject("SELECT 1/2", String.class));
    cases.put(
        "--   a string bound to a JSON column, read back",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE doc (id INT PRIMARY KEY, payload JSON)");
          jdbc.update("INSERT INTO doc VALUES (1, ?)", "{\"a\":1}");
          return jdbc.queryForObject("SELECT payload FROM doc", String.class);
        });
    cases.put(
        "P9.1 DATE_FORMAT",
        (jdbc, _) -> jdbc.queryForObject("SELECT DATE_FORMAT('2027-03-01', '%Y%m')", String.class));
    cases.put(
        "P9.2 payload->>'$.a'",
        (jdbc, _) -> jdbc.queryForObject("SELECT payload->>'$.a' FROM doc", String.class));
    cases.put(
        "P9.3 JSON_TABLE",
        (jdbc, _) ->
            jdbc.queryForObject(
                "SELECT SUM(n) FROM JSON_TABLE('[1,2]', '$[*]' COLUMNS (n INT PATH '$')) t",
                String.class));
    cases.put(
        "--   INSERT ... ON DUPLICATE KEY UPDATE, rows affected by the second one",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE price (id INT PRIMARY KEY, amount INT)");
          var sql =
              "INSERT INTO price (id, amount) VALUES (1, ?) ON DUPLICATE KEY UPDATE amount ="
                  + " VALUES(amount)";
          jdbc.update(sql, 10);
          return jdbc.update(sql, 20)
              + ", amount "
              + jdbc.queryForObject("SELECT amount FROM price", Integer.class);
        });
    cases.put(
        "P9.4 9 characters into VARCHAR(8)",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE leg (flight_no VARCHAR(8))");
          return jdbc.update("INSERT INTO leg VALUES ('CX1234567')");
        });
    cases.put(
        "P9.5 the same primary key twice",
        (jdbc, _) -> {
          jdbc.execute("CREATE TABLE pk (id INT PRIMARY KEY)");
          jdbc.update("INSERT INTO pk VALUES (1)");
          return jdbc.update("INSERT INTO pk VALUES (1)");
        });
  }

  static int seats(Connection c) throws Exception {
    try (var rs = c.createStatement().executeQuery("SELECT seats FROM stock WHERE id = 1")) {
      rs.next();
      return rs.getInt(1);
    }
  }

  /**
   * Things that depend on how the server is configured, so even a container only helps when it is
   * configured like production.
   */
  static void mysqlOnly(DataSource db) throws Exception {
    try (var c = db.getConnection()) {
      var jdbc = new JdbcTemplate(new SingleConnectionDataSource(c, true));
      jdbc.execute("SET SESSION sql_mode = ''");
      jdbc.update("INSERT INTO leg VALUES ('CX1234567')");
      Report.line(
          "P9.6 MySQL only, sql_mode = '': 9 characters into VARCHAR(8) are stored as "
              + jdbc.queryForObject("SELECT flight_no FROM leg", String.class));
      for (var collation : new String[] {"utf8mb4_unicode_ci", "utf8mb4_0900_ai_ci"})
        Report.line(
            "--   MySQL only, "
                + collation
                + ": 'a' = 'a ' is "
                + jdbc.queryForObject(
                    "SELECT _utf8mb4'a' COLLATE " + collation + " = _utf8mb4'a '", String.class));
    }
  }
}
