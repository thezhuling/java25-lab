package lab.jpa;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lab.jpa.check.ModernProbe;
import lab.jpa.check.SqlRecorder;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 30-jpa-core
/// ```
///
/// Starts modern on a random port with the database lesson_30, which is dropped afterwards.
class ExerciseCheck {
  static int failed;

  static void run(Path jar, Database db) throws Exception {
    db.run(
        """
        create table lesson_30.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_30.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """,
        "insert into lesson_30.quote (id, origin, destination, depart_date, adults) values (1,"
            + " 'HKG', 'SIN', '2031-07-01', 1)",
        "insert into lesson_30.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, baggage, depart_at, valid_until) values"
            + " (1,'alpha','CX1','Cathay','ECONOMY',900,'CNY','20kg','2031-07-01 08:00','2031-06-01"
            + " 00:00'), (1,'beta','CX2','Cathay','ECONOMY',800,'CNY',null,'2031-07-01"
            + " 09:00','2031-06-01 00:00')");
    var classes = Files.createTempDirectory("probe");
    var folder = classes.resolve("lab/jpa/check");
    Files.createDirectories(folder);
    for (var type : List.of(ModernProbe.class, SqlRecorder.class))
      try (var in = type.getResourceAsStream(type.getSimpleName() + ".class")) {
        Files.copy(in, folder.resolve(type.getSimpleName() + ".class"));
      }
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
      String others = others(db);
      check(
          "patch the price: SELECT at once, UPDATE at commit",
          "true | [select] | commit [update]",
          modern.ask("tx patch 1 850 -"));
      check("   the baggage is still there", "850.00 20kg, 800.00 NULL", offers(db));
      check(
          "patch the baggage",
          "true | [select] | commit [update]",
          modern.ask("tx patch 2 - 30kg"));
      check("   the price is still there", "850.00 20kg, 800.00 30kg", offers(db));
      check(
          "patch with the values it has: no UPDATE",
          "true | [select] | commit []",
          modern.ask("tx patch 1 850.0 20kg"));
      check(
          "patch an offer that does not exist",
          "false | [select] | commit []",
          modern.ask("tx patch 999 1 -"));
      check(
          "patch, the caller has no transaction",
          "true | [select, update]",
          modern.ask("alone patch 1 860 -"));
      check("   it is in the database", "860.00 20kg, 800.00 30kg", offers(db));
      for (var caller : List.of("alone", "tx")) {
        String answer = modern.ask(caller + " previewDiscount 1 10.50");
        check(
            "preview, "
                + (caller.equals("tx")
                    ? "inside a writing transaction"
                    : "the caller has no transaction")
                + ": right prices",
            "[849.50, 789.50]",
            answer.replaceAll(" \\|.*", ""));
        check(
            "   only SELECT, 2 at most: " + answer.replaceFirst(".*?\\| ", ""),
            "true",
            "" + answer.matches("[^|]*\\| \\[select(, select)?]( \\| commit \\[])?"));
        check("   the database is unchanged", "860.00 20kg, 800.00 30kg", offers(db));
      }
      check("no other column has changed", others, others(db));
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED modern did not answer: "
              + e.getMessage().lines().filter(l -> !l.isBlank()).limit(40).toList());
    } finally {
      try (var files = Files.walk(classes)) {
        for (var p : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    if (failed > 0) System.exit(1);
  }

  static String offers(Database db) {
    return String.join(
        ", ",
        db.rows(
            "select concat(price, ' ', coalesce(baggage, 'NULL')) from lesson_30.quote_offer order"
                + " by id"));
  }

  static String others(Database db) {
    return String.join(
        ", ",
        db.rows(
            "select concat_ws(' ', id, quote_id, supplier, flight_no, carrier, cabin, currency,"
                + " depart_at, valid_until) from lesson_30.quote_offer order by id"));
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
