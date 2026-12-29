package lab.tx;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The database lesson_28 on the MySQL of bin/up. Nothing global is changed. */
class Db {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int ROWS = 300;

  static void create() throws SQLException {
    sql(
        "drop database if exists lesson_28",
        "create database lesson_28 character set utf8mb4",
        "create table lesson_28.fare (id bigint primary key, price decimal(10,2) not null)",
        "insert into lesson_28.fare with recursive n (i) as (select 1 union all select i + 1 from n"
            + " where i < "
            + ROWS
            + ") select i, 500 + i from n",
        "create table lesson_28.auto_id (id bigint primary key auto_increment, note varchar(32))",
        "create table lesson_28.given_id (id bigint primary key, note varchar(32))");
  }

  static void drop() {
    try {
      sql("drop database if exists lesson_28");
    } catch (SQLException e) {
      System.err.println("lesson_28 not dropped: " + e);
    }
  }

  static void sql(String... statements) throws SQLException {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  static String value(String query) throws SQLException {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement();
        var r = s.executeQuery(query)) {
      r.next();
      return r.getString(1);
    }
  }

  /**
   * Milliseconds of the query on a connection that is already there, no transaction: the median of
   * 200, after 200 to warm up.
   */
  static double alone() throws SQLException {
    var ms = new ArrayList<Double>();
    try (var c = DriverManager.getConnection(MYSQL + "lesson_28" + OPTIONS, "root", "lab");
        var s = c.prepareStatement("select id, price from fare where id = ?")) {
      for (int i = 0; i < 400; i++) {
        long t = System.nanoTime();
        s.setLong(1, 1 + i % ROWS);
        try (var r = s.executeQuery()) {
          r.next();
        }
        if (i >= 200) ms.add((System.nanoTime() - t) / 1e6);
      }
    }
    return Main.median(List.copyOf(ms));
  }
}
