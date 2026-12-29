package lab.bulk;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** The database lesson_33, the pools, and the counters MySQL keeps for each connection. */
class Db {
  static final String SERVER = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      URL = SERVER + "lesson_33" + OPTIONS;
  static final String TABLE =
      """
      create table lesson_33.%s (id bigint not null auto_increment primary key, origin char(3) not null,
        destination char(3) not null, carrier varchar(64) not null, flight_no varchar(8) not null, price decimal(10,2) not null,
        currency char(3) not null, baggage varchar(32) null, depart_at datetime not null, created_at datetime not null%s)\
      """;

  private static String localInfile; // the value before we touched it

  static void sql(String... statements) {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  static String value(String query) {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement();
        var r = s.executeQuery(query)) {
      return r.next() ? r.getString(1) : null;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  static void create() {
    sql("drop database if exists lesson_33", "create database lesson_33 character set utf8mb4");
  }

  /** The only global setting the lesson changes. */
  static synchronized void allowLocalInfile() {
    localInfile = value("select @@global.local_infile");
    sql("set global local_infile = 1");
  }

  static synchronized void restoreLocalInfile() {
    if (localInfile == null) return;
    sql("set global local_infile = " + localInfile);
    localInfile = null;
  }

  static void cleanUp() {
    restoreLocalInfile();
    sql("drop database if exists lesson_33");
  }

  static HikariDataSource pool(int size, Map<String, String> driver) {
    var config = new HikariConfig();
    config.setJdbcUrl(URL);
    config.setUsername("root");
    config.setPassword("lab");
    config.setMaximumPoolSize(size);
    config.setMinimumIdle(size);
    driver.forEach(config::addDataSourceProperty);
    return new HikariDataSource(config);
  }

  /** What the connections of a pool have sent so far, reading it not counted. */
  record Sent(long commands, long inserts, long selects) {
    Sent minus(Sent before) {
      return new Sent(
          commands - before.commands, inserts - before.inserts, selects - before.selects);
    }
  }

  /**
   * Session counters, because other programs use the same MySQL. Subtract two of them: the second
   * one has seen its own SHOW, therefore the correction.
   */
  static Sent sent(DataSource pool, int size, boolean after) throws SQLException {
    var borrowed = new ArrayList<Connection>();
    long commands = 0, inserts = 0, selects = 0;
    try {
      for (int i = 0; i < size; i++) borrowed.add(pool.getConnection());
      for (var c : borrowed)
        try (var s = c.createStatement();
            var r =
                s.executeQuery(
                    "show session status where variable_name in ('Questions', 'Com_insert',"
                        + " 'Com_select')")) {
          while (r.next())
            switch (r.getString(1)) {
              case "Questions" -> commands += r.getLong(2) - (after ? 1 : 0);
              case "Com_insert" -> inserts += r.getLong(2);
              default -> selects += r.getLong(2);
            }
        }
    } finally {
      for (var c : borrowed) c.close();
    }
    return new Sent(commands, inserts, selects);
  }

  static List<String> rows(Statement s, String query) throws SQLException {
    var rows = new ArrayList<String>();
    try (var r = s.executeQuery(query)) {
      while (r.next()) rows.add(r.getString(1));
    }
    return rows;
  }
}
