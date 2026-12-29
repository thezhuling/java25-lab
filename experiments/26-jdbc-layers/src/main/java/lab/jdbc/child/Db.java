package lab.jdbc.child;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.DriverManager;
import java.sql.SQLException;

class Db {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";

  static void create() throws SQLException {
    sql(
        "drop database if exists lesson_26",
        "create database lesson_26 character set utf8mb4",
        "create table lesson_26.airport (id int primary key auto_increment, code varchar(20) not"
            + " null, city varchar(40) not null)",
        "insert into lesson_26.airport (code, city) values ('HKG', 'Hong Kong'), ('TPE',"
            + " 'Taipei')");
  }

  static void drop() throws SQLException {
    sql("drop database if exists lesson_26");
  }

  static void sql(String... statements) throws SQLException {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  /** One connection, so every borrower gets the same one. */
  static HikariDataSource pool(String moreOptions) {
    var pool = new HikariDataSource();
    pool.setJdbcUrl(
        MYSQL + "lesson_26" + OPTIONS + "&socketFactory=" + Wire.class.getName() + moreOptions);
    pool.setUsername("root");
    pool.setPassword("lab");
    pool.setMaximumPoolSize(1);
    return pool;
  }
}
