package lab.orm;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Creates and drops lesson_29, and counts on the server what its clients send. This connection
 * itself has no default database.
 */
class Database implements AutoCloseable {
  static final String URL = "jdbc:mysql://127.0.0.1:13306/",
      NAME = "lesson_29",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  private static final String OURS =
      " join performance_schema.threads t using (thread_id) where t.processlist_db = '"
          + NAME
          + "' ";

  /** driver: queries that Connector/J sends on its own, they are part of sql. */
  record Commands(int sql, int driver, int all, String kinds) {
    @Override
    public String toString() {
      return all + " (" + kinds + ")";
    }
  }

  private final Connection connection;
  private final Thread hook = new Thread(this::drop);
  private List<Object[]> before = List.of();
  private long since, driver;
  private int quotes;

  Database() throws SQLException {
    connection = DriverManager.getConnection(URL + OPTIONS, "root", "lab");
    Runtime.getRuntime().addShutdownHook(hook);
    run(
        "drop database if exists " + NAME,
        "create database " + NAME,
        "create table lesson_29.markup_rule (id bigint not null auto_increment primary key,"
            + " supplier varchar(16) not null, carrier varchar(8) not null, markup decimal(6,2) not"
            + " null, active boolean not null)",
        """
        create table lesson_29.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3), key idx_date (depart_date))\
        """,
        """
        create table lesson_29.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(8) not null, cabin varchar(16) not null, price decimal(12,2) not null, depart_at datetime not null,
          created_at datetime(3) not null default current_timestamp(3), key idx_quote (quote_id), key idx_search (carrier, cabin, price))\
        """);
  }

  /**
   * Fixed data. The last tenth has its own carrier and date, so that changing prices there does not
   * touch the search or the report.
   */
  void seed(int n) throws SQLException {
    quotes = n;
    run(
        "truncate table lesson_29.markup_rule",
        "truncate table lesson_29.quote",
        "truncate table lesson_29.quote_offer",
        "set session cte_max_recursion_depth = 100000",
        "insert into lesson_29.markup_rule select n, elt(1 + n % 3, 'alpha', 'beta', 'gamma'),"
            + " elt(1 + n % 8, 'CX','SQ','TG','KA','MH','GA','VN','PR'), n % 50 + 0.5, n % 2 from ("
            + numbers(1000)
            + ") x",
        "insert into lesson_29.quote select n, elt(1 + n % 5, 'HKG','SZX','CAN','PVG','PEK'), elt(1"
            + " + n % 4, 'SIN','BKK','KUL','CGK'), if(n > "
            + n * 9 / 10
            + ", '2032-06-01', date '2031-06-01' + interval n % 90 day), 1 + n % 3, '2031-01-01'"
            + " from ("
            + numbers(n)
            + ") x",
        "insert into lesson_29.quote_offer select 5 * (q.id - 1) + k.n, q.id, elt(1 + k.n % 3,"
            + " 'alpha', 'beta', 'gamma'), concat('F', 100 + (q.id * 7 + k.n) % 900),"
            + " if(q.depart_date > '2032-01-01', 'ZZ', elt(1 + (q.id + k.n) % 8,"
            + " 'CX','SQ','TG','KA','MH','GA','VN','PR')), if(k.n % 2, 'ECONOMY', 'BUSINESS'), 500"
            + " + (q.id * 7919 + k.n * 104729) % 300000 / 100, q.depart_date + interval 6 + k.n"
            + " hour, '2031-01-01' from lesson_29.quote q join ("
            + numbers(5)
            + ") k",
        "analyze table lesson_29.markup_rule, lesson_29.quote, lesson_29.quote_offer");
  }

  private static String numbers(int n) {
    return "with recursive s (n) as (select 1 union all select n + 1 from s where n < "
        + n
        + ") select n from s";
  }

  /** Removes what the timed inserts have added. */
  void trim() throws SQLException {
    run(
        "delete from lesson_29.quote where id > " + quotes,
        "delete from lesson_29.quote_offer where quote_id > " + quotes);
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
      if (i == 100)
        throw new IllegalStateException("the pool does not reach " + size + " connections");
      Thread.sleep(50);
    }
    Thread.sleep(100);
  }

  void reset() throws Exception {
    Thread.sleep(20);
    before = summary();
    driver = driverQueries();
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

  private long driverQueries() throws SQLException {
    return ((Number)
            rows("select coalesce(sum(count_star), 0) from"
                    + " performance_schema.events_statements_summary_by_digest where schema_name ="
                    + " '"
                    + NAME
                    + "' and digest_text like 'SELECT @@SESSION%'")
                .getFirst()[0])
        .longValue();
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
      if (List.of("select", "insert", "insert_select", "update", "delete").contains(kind)) sql += n;
    }
    return new Commands(sql, (int) (driverQueries() - driver), all, String.join(", ", kinds));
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

  String content() throws SQLException {
    var s = new StringBuilder();
    for (var q :
        List.of(
            "select count(*), sum(crc32(concat_ws('|', id, supplier, carrier, markup, active)))"
                + " from lesson_29.markup_rule",
            "select count(*), sum(crc32(concat_ws('|', id, origin, destination, depart_date,"
                + " adults))) from lesson_29.quote",
            "select count(*), sum(crc32(concat_ws('|', id, quote_id, supplier, flight_no, carrier,"
                + " cabin, price, depart_at))) from lesson_29.quote_offer"))
      s.append(rows(q).getFirst()[0])
          .append(" rows, checksum ")
          .append(rows(q).getFirst()[1])
          .append("; ");
    return s.toString();
  }

  Object lostCreatedAt() throws SQLException {
    return rows("select count(*) from lesson_29.quote_offer where quote_id = 1 and created_at <>"
            + " '2031-01-01'")
        .getFirst()[0];
  }

  Object offerIds() throws SQLException {
    return rows("select group_concat(id order by id) from lesson_29.quote_offer where quote_id = 1")
        .getFirst()[0];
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
    try (var c = DriverManager.getConnection(URL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      s.execute("drop database if exists " + NAME);
    } catch (SQLException e) {
      System.err.println("lesson_29 not dropped: " + e);
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
    drop();
    Runtime.getRuntime().removeShutdownHook(hook);
  }
}
