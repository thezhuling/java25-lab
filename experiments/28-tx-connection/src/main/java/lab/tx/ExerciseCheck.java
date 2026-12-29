package lab.tx;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import lab.tx.check.ModernProbe;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 28-tx-connection
/// ```
///
/// Starts modern twice on a random port with the database lesson_28 and a slow supplier of its own.
class ExerciseCheck {
  static final int REMOTE_MS = 500;
  static final AtomicInteger calls = new AtomicInteger();
  static volatile int status = 200;
  static volatile String meanwhile; // SQL that somebody else runs while alpha is thinking
  static int failed;

  static int run(Path jar) throws Exception {
    tables();
    var alpha = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    alpha.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    alpha.createContext(
        "/",
        x -> {
          x.getRequestBody().readAllBytes();
          boolean asked = x.getRequestURI().getPath().equals("/alpha/search");
          if (asked) calls.incrementAndGet();
          try {
            Thread.sleep(REMOTE_MS);
            var sql = meanwhile;
            if (asked && sql != null) Db.sql(sql);
          } catch (Exception e) {
            System.out.println("        " + e);
          }
          var body =
              """
              {"offers":[{"flightNo":"XA1","carrier":"Demo","cabin":"ECONOMY","price":111.50,"currency":"CNY","baggage":null,"departAt":"2031-07-01T08:30:00","validUntil":"2031-07-01T00:00:00+08:00"},
              {"flightNo":"XA9","carrier":"Demo","cabin":"ECONOMY","price":999.00,"currency":"CNY","baggage":null,"departAt":"2031-07-01T09:30:00","validUntil":"2031-07-01T00:00:00+08:00"}]}\
              """
                  .getBytes();
          x.getResponseHeaders().set("Content-Type", "application/json");
          x.sendResponseHeaders(status, body.length);
          x.getResponseBody().write(body);
          x.close();
        });
    alpha.start();
    var classes = Files.createTempDirectory("probe");
    var target = classes.resolve(ModernProbe.class.getName().replace('.', '/') + ".class");
    Files.createDirectories(target.getParent());
    try (var in = ModernProbe.class.getResourceAsStream("ModernProbe.class")) {
      Files.copy(in, target);
    }
    try {
      var url = "--supplier.url=http://127.0.0.1:" + alpha.getAddress().getPort();
      System.out.println("--- with your settings");
      try (var modern = modern(jar, classes, url)) {
        check("spring.datasource.connection-fetch", "lazy", modern.ask("fetch"));
        check("a transaction without SQL borrows nothing", "0", modern.ask("empty"));
      }
      System.out.println("--- with connection-fetch=eager, so that lazy cannot hide anything");
      try (var modern = modern(jar, classes, url, "--spring.datasource.connection-fetch=eager")) {
        check("refresh quote 2", "true", modern.ask("refresh 2")); // also the warm-up
        double before = Double.parseDouble(modern.ask("held"));
        calls.set(0);
        check("refresh quote 1", "true", modern.ask("refresh 1"));
        double held = Double.parseDouble(modern.ask("held")) - before;
        check("   alpha was asked", "1", "" + calls.get());
        System.out.printf(
            "        alpha took %d ms, all connections together were held %.0f ms%n",
            REMOTE_MS, held);
        check(
            "   no connection was held while alpha was thinking",
            "true",
            "" + (held < REMOTE_MS / 2.0));
        check(
            "   only the price of the flight that alpha still has",
            "1 alpha XA1 111.50 20kg, 1 alpha XA2 200.00 20kg, 1 beta XA1 300.00 20kg",
            offers(1));

        meanwhile =
            "update lesson_28.quote_offer set baggage = '30kg', price = 5 where quote_id = 3";
        check(
            "refresh quote 3, somebody changes the baggage meanwhile",
            "true",
            modern.ask("refresh 3"));
        check(
            "   that change is still there",
            "3 alpha XA1 111.50 30kg, 3 alpha XA2 5.00 30kg, 3 beta XA1 5.00 30kg",
            offers(3));
        meanwhile = "delete from lesson_28.quote_offer where quote_id = 4";
        String gone = modern.ask("refresh 4");
        check("refresh quote 4, its offers disappear meanwhile", "false", gone);
        check("   they do not come back", "", offers(4));
        meanwhile = null;

        calls.set(0);
        check("refresh a quote that does not exist", "false", modern.ask("refresh 99"));
        check("   alpha was not asked", "0", "" + calls.get());
        check(
            "called inside a transaction: refuses",
            "throws IllegalTransactionStateException",
            modern.ask("refresh-in-tx 5"));
        check("   before alpha was asked", "0", "" + calls.get());
        status = 500;
        check("alpha fails", "false", modern.ask("refresh 5"));
        check(
            "   nothing has changed",
            "5 alpha XA1 100.00 20kg, 5 alpha XA2 200.00 20kg, 5 beta XA1 300.00 20kg",
            offers(5));
      }
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED modern did not answer: "
              + e.getMessage().lines().filter(l -> !l.isBlank()).limit(40).toList());
    } finally {
      alpha.stop(0);
      try (var files = Files.walk(classes)) {
        for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    return failed == 0 ? 0 : 1;
  }

  static Proc modern(Path jar, Path classes, String... options) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                "-Duser.timezone=Asia/Shanghai",
                "-Dloader.path=" + classes,
                "-Dloader.main=lab.modern.ModernApp",
                "-cp",
                jar.toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
                "--spring.main.sources=" + ModernProbe.class.getName(),
                "--server.port=0",
                "--spring.datasource.url=" + Db.MYSQL + "lesson_28" + Db.OPTIONS));
    command.addAll(List.of(options));
    return new Proc(command);
  }

  static String offers(int quote) throws Exception {
    var all =
        Db.value(
            "select group_concat(concat_ws(' ', quote_id, supplier, flight_no, price, baggage)"
                + " order by id separator ', ') from lesson_28.quote_offer where quote_id = "
                + quote);
    return all == null ? "" : all;
  }

  static void tables() throws Exception {
    Db.sql(
        "drop database if exists lesson_28",
        "create database lesson_28 character set utf8mb4",
        """
        create table lesson_28.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_28.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """,
        "insert into lesson_28.quote (id, origin, destination, depart_date, adults) values"
            + " (1,'HKG','SIN','2031-07-01',1), (2,'HKG','SIN','2031-07-01',1),"
            + " (3,'HKG','SIN','2031-07-01',1), (4,'HKG','SIN','2031-07-01',1),"
            + " (5,'HKG','SIN','2031-07-01',1)");
    for (int quote = 1; quote <= 5; quote++)
      for (var offer :
          List.of(
              "'alpha','XA1','Demo','ECONOMY',100",
              "'alpha','XA2','Demo','ECONOMY',200",
              "'beta','XA1','Demo','ECONOMY',300"))
        Db.sql(
            "insert into lesson_28.quote_offer (quote_id, supplier, flight_no, carrier, cabin,"
                + " price, currency, baggage, depart_at, valid_until) values ("
                + quote
                + ","
                + offer
                + ",'CNY','20kg','2031-07-01 08:30','2031-07-01 00:00')");
  }

  static void check(String what, String expected, String actual) {
    boolean ok = expected.equals(actual);
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok     " : "FAILED ")
            + what
            + (ok ? "" : "\n         expected " + expected + "\n         got      " + actual));
  }
}
