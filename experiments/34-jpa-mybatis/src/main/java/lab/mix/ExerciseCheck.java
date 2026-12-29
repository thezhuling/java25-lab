package lab.mix;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import lab.mix.check.ModernProbe;
import lab.mix.check.MybatisRecorder;
import lab.mix.check.SqlRecorder;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 34-jpa-mybatis
/// ```
///
/// Starts modern on a random port with the database lesson_34, which is dropped afterwards.
class ExerciseCheck {
  static final String LEGACY_SQL =
      "select supplier, flight_no, carrier, cabin, price, currency, baggage, depart_at, valid_until"
          + " from quote_offer where quote_id = ? order by id";
  static int failed;

  static void run(Path jar, Database db) throws Exception {
    var classes = Files.createTempDirectory("probe");
    var folder = Files.createDirectories(classes.resolve("lab/mix/check"));
    for (var type : List.of(ModernProbe.class, MybatisRecorder.class, SqlRecorder.class))
      try (var in = type.getResourceAsStream(type.getSimpleName() + ".class")) {
        Files.copy(in, folder.resolve(type.getSimpleName() + ".class"));
      }
    db.resetQuotes();
    try (var modern =
        new Proc(
            List.of(
                "-Duser.timezone=Asia/Shanghai",
                "-Dloader.path=" + classes,
                "-Dloader.main=lab.modern.ModernApp",
                "-cp",
                jar.toAbsolutePath().toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
                "--spring.main.sources=" + ModernProbe.class.getName(),
                "--server.port=0",
                "--spring.datasource.url=" + Database.URL,
                "--spring.jpa.properties.hibernate.session_factory.statement_inspector="
                    + SqlRecorder.class.getName()))) {
      checks(modern, db);
      http(modern.hello.replaceAll("\\D", ""));
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED modern did not answer: "
              + e.getMessage().lines().filter(l -> !l.isBlank()).limit(40).toList());
    } finally {
      try (var files = Files.walk(classes)) {
        for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    if (failed > 0) System.exit(1);
  }

  static void checks(Proc modern, Database db) {
    if (modern.hello.contains("without MyBatis")) {
      check("modern has MyBatis", "yes", "no, the other checks need it");
      return;
    }
    check("QuoteMapper.findOffers has the SQL of legacy", LEGACY_SQL, plain(modern.ask("sql")));
    check("the mapper reads", "[900.00 20kg, 800.00 -]", modern.ask("alone mapper"));

    check(
        "change the price, the caller has no transaction",
        "[900.00 20kg, 800.00 -] -> [850.00 20kg, 800.00 -]",
        modern.ask("alone change 1 1 850 -"));
    check("   it is in the database", "[850.00 20kg, 800.00 -]", offers(db));
    db.resetQuotes();
    var sql = modern.ask("alone change 1 1 850 30kg +sql");
    check(
        "   both lists come from MyBatis, the change from JPA, in one transaction: " + sql,
        "true",
        "" + sql.matches(".*\\[mybatis select, (jpa select, )*jpa update, mybatis select]"));

    db.resetQuotes();
    traps(
        "inside a transaction",
        "[900.00 20kg, 800.00 -] -> [850.00 20kg, 800.00 -]",
        modern.ask("tx change 1 1 850 -, mysql").split(" / "));
    db.resetQuotes();
    traps(
        "the caller has already read with the same mapper",
        "[900.00 20kg, 800.00 -] -> [900.00 20kg, 800.00 25kg]",
        last(2, modern.ask("tx mapper, change 1 2 - 25kg, mysql").split(" / ")));
    db.resetQuotes();
    traps(
        "the caller has read, then changed offer 2 with JPA: that is in both lists",
        "[900.00 20kg, 777.00 -] -> [850.00 20kg, 777.00 -]",
        last(2, modern.ask("tx mapper, patch 2 777 -, change 1 1 850 -, mysql").split(" / ")));
    db.resetQuotes();
    traps(
        "twice in a transaction: the second starts where the first has ended",
        "[850.00 20kg, 800.00 -] -> [840.00 20kg, 800.00 -]",
        last(2, modern.ask("tx change 1 1 850 -, change 1 1 840 -, mysql").split(" / ")));

    db.resetQuotes();
    check(
        "the caller fails afterwards",
        "[900.00 20kg, 800.00 -] -> [850.00 20kg, 800.00 -]",
        modern.ask("rollback change 1 1 850 -"));
    check("   nothing is changed", "[900.00 20kg, 800.00 -]", offers(db));
    check(
        "an offer that does not exist: both lists are equal",
        "[900.00 20kg, 800.00 -] -> [900.00 20kg, 800.00 -]",
        modern.ask("alone change 1 999 1 -"));
  }

  /** Says which of the two causes it is: MySQL is asked on the same connection. */
  static void traps(String what, String expected, String[] answers) {
    var got = answers[0];
    var mysql = answers.length > 1 ? answers[1] : "?";
    check(what, expected, got);
    if (expected.equals(got) || !got.contains(" -> ") || answers.length < 2) return;
    boolean sent = expected.endsWith("-> " + mysql);
    System.out.println(
        "         MySQL, asked right afterwards on the same connection: "
            + mysql
            + "\n         "
            + (sent
                ? "the change has been sent, so a mapper has answered from its cache, or was asked"
                    + " before the flush"
                : "the change has NOT been sent: JPA has not flushed"));
  }

  static String[] last(int n, String[] all) {
    return all.length < n ? all : java.util.Arrays.copyOfRange(all, all.length - n, all.length);
  }

  static void http(String port) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var answer =
          client.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes/1")).build(),
              HttpResponse.BodyHandlers.ofString());
      check(
          "GET /quotes/1 still answers",
          "200 true",
          answer.statusCode() + " " + answer.body().contains("\"flightNo\":\"CX2\""));
    }
  }

  static String plain(String sql) {
    return sql.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll(" ?, ?", ", ");
  }

  static String offers(Database db) {
    return db.rows(
            "select concat(price, ' ', coalesce(baggage, '-')) from lesson_34.quote_offer order by"
                + " id")
        .toString();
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
