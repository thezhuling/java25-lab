package lab.upgrade;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** The database of this lesson, on the MySQL of bin/up. */
class Db {
  static final String SERVER = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      URL = SERVER + "lesson_44" + OPTIONS;

  static void create() throws SQLException {
    server("drop database if exists lesson_44", "create database lesson_44");
  }

  static void drop() throws SQLException {
    server("drop database if exists lesson_44");
  }

  private static void server(String... statements) throws SQLException {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab")) {
      execute(c, statements);
    }
  }

  static void execute(Connection c, String... statements) throws SQLException {
    try (var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  static HikariDataSource pool() {
    return pool("");
  }

  static HikariDataSource pool(String moreOptions) {
    var config = new HikariConfig();
    config.setJdbcUrl(URL + moreOptions);
    config.setUsername("root");
    config.setPassword("lab");
    config.setMaximumPoolSize(1);
    return new HikariDataSource(config);
  }
}
