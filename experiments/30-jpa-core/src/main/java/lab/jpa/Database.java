package lab.jpa;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Creates and drops lesson_30, reads it without JPA, and counts on the server what its clients
 * send.
 */
class Database implements AutoCloseable {
  static final String NAME = "lesson_30",
      SERVER = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      URL = SERVER + NAME + OPTIONS;

  private final Connection connection; // has no default database, so it does not count itself
  private final Thread hook = new Thread(this::drop);

  Database() throws SQLException {
    connection = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
    Runtime.getRuntime().addShutdownHook(hook);
    run(
        "drop database if exists lesson_30",
        "create database lesson_30",
        "create table lesson_30.fare (id bigint not null auto_increment primary key, route"
            + " varchar(16) not null, price decimal(10,2) not null, note varchar(32) null, version"
            + " int not null default 0)",
        "create table lesson_30.offer (id bigint not null auto_increment primary key, fare_id"
            + " bigint not null, supplier varchar(16) not null)",
        "create table lesson_30.trip (id bigint not null auto_increment primary key)",
        "create table lesson_30.leg (id bigint not null auto_increment primary key, trip_id bigint"
            + " not null)");
  }

  void reset() {
    run(
        "truncate table lesson_30.fare",
        "truncate table lesson_30.offer",
        "truncate table lesson_30.trip",
        "truncate table lesson_30.leg",
        "insert into lesson_30.fare (route, price, note) values ('HKG-SIN', 100, 'old'),"
            + " ('HKG-BKK', 200, 'old'), ('HKG-KUL', 300, 'old')",
        "insert into lesson_30.offer (fare_id, supplier) values (1, 'alpha'), (1, 'beta')",
        "insert into lesson_30.trip values (1)",
        "insert into lesson_30.leg values (1, 1), (2, 1)");
  }

  /** Row 4 if the scenario has added it, otherwise row 1. */
  String state(boolean trips) {
    if (trips)
      return rows("select concat((select count(*) from lesson_30.trip), ' trips, ', (select"
              + " count(*) from lesson_30.leg), ' legs')")
          .getFirst();
    var r =
        rows(
            "select concat('row ', id, ': price ', price, ', note ', coalesce(note, 'NULL'), ',"
                + " version ', version) from lesson_30.fare where id in (1, 4) order by id desc");
    return r.isEmpty() ? "row 1 is gone" : r.getFirst();
  }

  /**
   * SELECT, INSERT, UPDATE and DELETE. Without the queries the driver sends on its own, those read
   * a session variable.
   */
  int statements() {
    return Integer.parseInt(
            rows("select coalesce(sum(s.count_star), 0) from"
                    + " performance_schema.events_statements_summary_by_thread_by_event_name s"
                    + " join performance_schema.threads t using (thread_id) where t.processlist_db"
                    + " = 'lesson_30' and s.event_name in ('statement/sql/select',"
                    + " 'statement/sql/insert', 'statement/sql/update', 'statement/sql/delete')")
                .getFirst())
        - Integer.parseInt(
            rows("select coalesce(sum(count_star), 0) from"
                    + " performance_schema.events_statements_summary_by_digest where schema_name ="
                    + " 'lesson_30' and digest_text like 'SELECT @@SESSION%'")
                .getFirst());
  }

  void awaitPool(int size) throws InterruptedException {
    for (int i = 0;
        !rows("select count(*) from performance_schema.threads where processlist_db = 'lesson_30'")
            .getFirst()
            .equals("" + size);
        i++) {
      if (i == 100)
        throw new IllegalStateException("the pool does not reach " + size + " connections");
      Thread.sleep(50);
    }
    Thread.sleep(100);
  }

  void run(String... statements) {
    try (var s = connection.createStatement()) {
      for (var sql : statements) s.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  List<String> rows(String sql) {
    try (var s = connection.createStatement();
        var rs = s.executeQuery(sql)) {
      var list = new ArrayList<String>();
      while (rs.next()) list.add(rs.getString(1));
      return list;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private void drop() {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      s.execute("drop database if exists lesson_30");
    } catch (SQLException e) {
      System.err.println("lesson_30 not dropped: " + e);
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
    drop();
    Runtime.getRuntime().removeShutdownHook(hook);
  }
}
