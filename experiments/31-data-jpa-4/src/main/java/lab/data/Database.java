package lab.data;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Creates and drops lesson_31, and counts on the server what its clients send. This connection
 * itself has no default database.
 */
class Database implements AutoCloseable {
  static final String SERVER = "jdbc:mysql://127.0.0.1:13306/",
      NAME = "lesson_31",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      URL = SERVER + NAME + OPTIONS;
  private static final String OURS =
      " join performance_schema.threads t using (thread_id) where t.processlist_db = '"
          + NAME
          + "' ";

  /** sql: select, insert, update, delete. all: also what handles transactions. */
  record Commands(int sql, int all, String kinds) {}

  private final Connection connection;
  private final Thread hook = new Thread(this::drop);
  private List<Object[]> before = List.of();
  private long since;

  Database() throws SQLException {
    connection = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
    Runtime.getRuntime().addShutdownHook(hook);
    run(
        "drop database if exists " + NAME,
        "create database " + NAME,
        "create table lesson_31.fare (id bigint not null auto_increment primary key, code"
            + " varchar(8) not null unique, carrier varchar(8) not null, price decimal(12,2) not"
            + " null, key (carrier))",
        "create table lesson_31.remark (id bigint not null auto_increment primary key, fare_id"
            + " bigint not null, text varchar(32) not null)");
  }

  /** 1000 fares, among them 5 of ZZ and 3 of YY. */
  void seed() throws SQLException {
    run(
        "truncate table lesson_31.remark",
        "truncate table lesson_31.fare",
        "insert into lesson_31.fare select n, concat('F', n), if(n <= 10, 'CX', if(n <= 15, 'ZZ',"
            + " if(n <= 18, 'YY', 'SQ'))), 500 + n from (with recursive s (n) as (select 1 union"
            + " all select n + 1 from s where n < 1000) select n from s) x");
  }

  /** Hikari opens its connections in the background, and that sends statements too. */
  void awaitPool(int size) throws Exception {
    for (int i = 0; ; i++) {
      if (rows("select count(*) from performance_schema.threads where processlist_db = '"
              + NAME
              + "'")
          .getFirst()[0]
          .toString()
          .equals("" + size)) break;
      if (i == 200)
        throw new IllegalStateException("the pool does not reach " + size + " connections");
      Thread.sleep(50);
    }
    Thread.sleep(100);
  }

  void reset() throws Exception {
    Thread.sleep(20);
    before = summary();
    var t =
        rows("select max(e.timer_start) from performance_schema.events_statements_history e" + OURS)
            .getFirst()[0];
    since = t == null ? 0 : ((Number) t).longValue();
  }

  private List<Object[]> summary() throws SQLException {
    return rows(
        "select s.event_name, sum(s.count_star) from"
            + " performance_schema.events_statements_summary_by_thread_by_event_name s"
            + OURS
            + "and s.count_star > 0 group by s.event_name order by 1");
  }

  /** What arrived since reset(). Pings of idle pool connections are not counted. */
  Commands commands() throws Exception {
    Thread.sleep(20);
    int sql = 0, all = 0;
    var kinds = new ArrayList<String>();
    for (var row : summary()) {
      int n = ((Number) row[1]).intValue();
      for (var old : before) if (old[0].equals(row[0])) n -= ((Number) old[1]).intValue();
      var kind = row[0].toString().replaceAll(".*/", "");
      if (n == 0 || kind.equals("Ping")) continue;
      kinds.add(n + " " + kind);
      all += n;
      if (kind.matches("select|insert|update|delete|update_multi|delete_multi")) sql += n;
    }
    return new Commands(sql, all, String.join(", ", kinds));
  }

  /** The server keeps the last 10 statements of a connection. */
  List<String> texts() throws SQLException {
    return rows(
            "select e.sql_text from performance_schema.events_statements_history e"
                + OURS
                + "and e.sql_text is not null and e.timer_start > "
                + since
                + " order by e.timer_start")
        .stream()
        .map(r -> r[0].toString().replaceAll("\\s+", " ").strip())
        .toList();
  }

  void run(String... statements) throws SQLException {
    try (var s = connection.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  List<Object[]> rows(String sql) throws SQLException {
    try (var s = connection.createStatement();
        var rs = s.executeQuery(sql)) {
      var list = new ArrayList<Object[]>();
      while (rs.next()) {
        var row = new Object[rs.getMetaData().getColumnCount()];
        for (int i = 0; i < row.length; i++) row[i] = rs.getObject(i + 1);
        list.add(row);
      }
      return list;
    }
  }

  private void drop() {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      s.execute("drop database if exists " + NAME);
    } catch (SQLException e) {
      System.err.println("lesson_31 not dropped: " + e);
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
    drop();
    Runtime.getRuntime().removeShutdownHook(hook);
  }
}
