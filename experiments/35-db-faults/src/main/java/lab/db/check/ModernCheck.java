package lab.db.check;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import lab.db.Mysql;
import lab.db.Proxy;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 35-db-faults
/// ```
///
/// It only looks at how modern behaves, any setting that does it is fine.
public class ModernCheck {
  static final int STUCK_S = 10, SILENT_S = 45;
  static int failed;

  public static int run(Path jar, int mysql) throws Exception {
    var seed = System.getenv("LAB_BLIND");
    if (seed != null) return Blind.show(jar, mysql, seed);
    // reading quote 2 takes 1 s, reading quote 3 takes minutes
    tables(
        mysql,
        1,
        "create view quotes_modern.quote as select d.* from quotes_modern.quote_data d where"
            + " d.id <> 3 and (d.id <> 2 or (select count(*) from quotes_modern.wait_1s where"
            + " sleep(0.1) = 0) = 10) or d.id = 3 and (select count(*) from quotes_modern.wait_long"
            + " where sleep(0.1) = 0) > 0");
    boolean finished = false;
    try (var proxy = new Proxy(mysql);
        var modern = new Modern(jar, proxy.port())) {
      ok("a normal request", modern.get("/quotes/1", 60));
      int from = modern.log().length();
      ok("a SELECT of 1 s is allowed", modern.get("/quotes/2", 20));
      ok(
          "a transaction that holds its connection for 1.5 s is allowed",
          modern.get("/extra/confirm?ms=1500", 20));
      check(
          !modern.log().substring(from).contains("leak detection triggered"),
          "   and is not reported as a leak",
          "a warning");
      ok(
          "6 s of short statements in one transaction, like an import",
          modern.get("/extra/batch", 30));

      from = modern.log().length();
      modern.get("/extra/mode/1", 5);
      ok("somebody forgets to close a connection", modern.get("/extra/report", 10));
      boolean seen = false;
      for (int i = 0; i < 24 && !seen; i++) {
        Thread.sleep(500);
        var log = modern.log().substring(from);
        seen = log.contains("leak detection triggered") && log.contains("Extra.report");
      }
      check(
          seen, "   the log names the method that borrowed it, within 12 s", "nothing in the log");
      modern.get("/extra/mode/0", 5);

      released(modern, mysql, "a SELECT that takes minutes", "/quotes/3");
      try (var other = Mysql.open(mysql)) {
        other.setAutoCommit(false);
        other
            .createStatement()
            .execute("update quotes_modern.quote_offer set baggage = '1kg' where id = 1");
        released(modern, mysql, "an UPDATE of a locked row", "/extra/edit/1");
        other.rollback();
      }
      ok("   afterwards the same UPDATE works", modern.get("/extra/edit/1", 5));

      var stuck =
          CompletableFuture.supplyAsync(() -> modern.get("/extra/confirm?ms=1000", SILENT_S));
      Thread.sleep(400);
      proxy.silent = true;
      var a = stuck.get();
      check(
          a.code() != 0,
          "the network goes silent in the middle of a transaction: the caller is back within "
              + SILENT_S
              + " s",
          "no answer");
      System.out.printf("        HTTP %d after %.1f s%n", a.code(), a.ms() / 1000.0);
      proxy.heal();
      recovers("   the network is back", modern);

      Mysql.docker("kill", Mysql.NAME);
      Mysql.docker("start", Mysql.NAME);
      Mysql.ready(mysql);
      recovers("MySQL was killed and is back", modern);
      finished = true;
    } catch (Exception e) {
      System.out.println("FAILED  " + e);
    }
    boolean passed = finished && failed == 0;
    System.out.println(
        passed
            ? "EXERCISE PASSED"
            : "EXERCISE FAILED, " + failed + " checks" + (finished ? "" : ", stopped early"));
    return passed ? 0 : 1;
  }

  static void released(Modern modern, int mysql, String what, String path) throws Exception {
    var a = modern.get(path, STUCK_S);
    check(a.code() != 0, what + ": the caller is back within " + STUCK_S + " s", "no answer");
    System.out.printf("        HTTP %d after %.1f s%n", a.code(), a.ms() / 1000.0);
    Thread.sleep(1500);
    // ask MySQL, the driver only knows what it sent
    var left =
        Mysql.rows(
            mysql,
            "select id from performance_schema.processlist where db = 'quotes_modern' and command"
                + " <> 'Sleep' and info is not null and time >= 1 and id <> connection_id()");
    check(left.isEmpty(), "   and MySQL has stopped it", left.size() + " still running");
    for (var id : left) Mysql.sql(mysql, "kill query " + id); // the next check needs a clean start
    Thread.sleep(500);
  }

  static void recovers(String what, Modern modern) throws Exception {
    long t = System.nanoTime();
    int good = 0;
    while (good < 10 && System.nanoTime() - t < 10e9) {
      good = modern.get("/quotes/1", 10).code() == 200 ? good + 1 : 0;
      Thread.sleep(50);
    }
    check(good >= 10, what + ": 10 requests in a row work within 10 s", "it did not recover");
  }

  static void ok(String what, Modern.Answer a) {
    check(a.code() == 200, what, "HTTP " + a.code() + " after " + a.ms() + " ms " + a.body());
  }

  static void check(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "ok      " : "FAILED  ") + what + (ok ? "" : ", saw " + seen));
  }

  /** The two tables of modern. The first one can be a view, to make reading it slow. */
  static void tables(int mysql, int offers, String view) throws Exception {
    Mysql.sql(
        mysql,
        "create database quotes_modern character set utf8mb4",
        "create table quotes_modern."
            + (view == null ? "quote" : "quote_data")
            + " (id bigint not null auto_increment primary key, origin char(3) not null,"
            + " destination char(3) not null, depart_date date not null, adults int not null,"
            + " created_at datetime(3) not null default current_timestamp(3))",
        "insert into quotes_modern."
            + (view == null ? "quote" : "quote_data")
            + " (origin, destination, depart_date, adults) with recursive n (i) as (select 1 union"
            + " all select i + 1 from n where i < 50) select 'HKG', 'TPE', '2031-07-01', 1 from n",
        "create table quotes_modern.quote_offer (id bigint not null auto_increment primary key,"
            + " quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not"
            + " null, carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2)"
            + " not null, currency char(3) not null, baggage varchar(32) null, depart_at datetime"
            + " not null, valid_until datetime not null, key idx_quote (quote_id))",
        "set session cte_max_recursion_depth = 10000000",
        "insert into quotes_modern.quote_offer (quote_id, supplier, flight_no, carrier, cabin,"
            + " price, currency, depart_at, valid_until) with recursive n (i) as (select 1 union"
            + " all select i + 1 from n where i < "
            + 50 * offers
            + ") select 1 + i % "
            + (offers == 1 ? 50 : 10 * offers)
            + ", 'alpha', 'XA1', 'Demo', 'ECONOMY', 100 + i % 997, 'CNY', '2031-07-01 08:30',"
            + " '2031-07-01 00:00' from n",
        "analyze table quotes_modern.quote_offer",
        "create table quotes_modern.wait_1s (id int primary key)",
        "insert into quotes_modern.wait_1s with recursive n (i) as (select 1 union all select i + 1"
            + " from n where i < 10) select i from n",
        "create table quotes_modern.wait_long (id int primary key)",
        "insert into quotes_modern.wait_long with recursive n (i) as (select 1 union all select i"
            + " + 1 from n where i < 5000) select i from n");
    if (view != null) Mysql.sql(mysql, view);
  }
}
