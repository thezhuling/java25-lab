package lab.mix;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Creates and drops lesson_34, reads it without JPA, and counts on the server what its clients
 * send.
 */
class Database implements AutoCloseable {
  static final String NAME = "lesson_34",
      SERVER = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      URL = SERVER + NAME + OPTIONS;

  private final Connection connection; // has no default database, so it does not count itself
  private final Thread hook = new Thread(this::drop);

  Database() throws SQLException {
    connection = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
    Runtime.getRuntime().addShutdownHook(hook);
    run(
        "drop database if exists lesson_34",
        "create database lesson_34",
        "create table lesson_34.fare (id bigint not null auto_increment primary key, route"
            + " varchar(16) not null, price decimal(10,2) not null, note varchar(32) null, version"
            + " int not null default 0)",
        "create table lesson_34.promo (code varchar(16) not null primary key, percent int not"
            + " null)",
        "create table lesson_34.extra (id bigint not null primary key, extra varchar(200) null)",
        """
        create table lesson_34.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_34.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """);
  }

  void reset() {
    run(
        "truncate table lesson_34.fare",
        "truncate table lesson_34.promo",
        "insert into lesson_34.fare (route, price, note) values ('HKG-SIN', 100, 'old'),"
            + " ('HKG-BKK', 200, 'old'), ('HKG-KUL', 300, 'old')",
        "insert into lesson_34.promo values ('SUMMER', 10)");
  }

  void resetQuotes() {
    run(
        "truncate table lesson_34.quote",
        "truncate table lesson_34.quote_offer",
        "insert into lesson_34.quote (origin, destination, depart_date, adults) values ('HKG',"
            + " 'SIN', '2031-07-01', 1)",
        "insert into lesson_34.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, baggage, depart_at, valid_until) values"
            + " (1,'alpha','CX1','Cathay','ECONOMY',900,'CNY','20kg','2031-07-01 08:00','2031-06-01"
            + " 00:00'), (1,'beta','CX2','Cathay','ECONOMY',800,'CNY',null,'2031-07-01"
            + " 09:00','2031-06-01 00:00')");
  }

  /** What is committed: this connection is in no transaction. */
  String committed(long id) {
    return rows("select concat(price, ' ', note, ' v', version) from lesson_34.fare where id = "
            + id)
        .getFirst();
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
                    + " = 'lesson_34' and s.event_name in ('statement/sql/select',"
                    + " 'statement/sql/insert', 'statement/sql/update', 'statement/sql/delete')")
                .getFirst())
        - Integer.parseInt(
            rows("select coalesce(sum(count_star), 0) from"
                    + " performance_schema.events_statements_summary_by_digest where schema_name ="
                    + " 'lesson_34' and digest_text like 'SELECT @@SESSION%'")
                .getFirst());
  }

  void awaitPool(int size) throws InterruptedException {
    for (int i = 0;
        !rows("select count(*) from performance_schema.threads where processlist_db = 'lesson_34'")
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
      s.execute("drop database if exists lesson_34");
    } catch (SQLException e) {
      System.err.println("lesson_34 not dropped: " + e);
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
    drop();
    Runtime.getRuntime().removeShutdownHook(hook);
  }
}
