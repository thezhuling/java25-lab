package lab.bulk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import lab.bulk.check.ModernProbe;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 33-bulk-write
/// ```
///
/// Starts modern on a random port with the database lesson_33, which is dropped afterwards. The URL
/// below has no rewriteBatchedStatements: it must come from another property.
class ExerciseCheck {
  static int failed;

  static int run(Path jar) throws Exception {
    Db.sql(
        """
        create table lesson_33.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_33.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """);
    var classes = Files.createTempDirectory("probe");
    var folder = classes.resolve("lab/bulk/check");
    Files.createDirectories(folder);
    for (var name : List.of("ModernProbe", "ModernProbe$Source"))
      try (var in = ModernProbe.class.getResourceAsStream(name + ".class")) {
        Files.copy(in, folder.resolve(name + ".class"));
      }
    try (var modern =
        new Proc(
            List.of(
                "-Duser.timezone=Asia/Shanghai",
                "-Dloader.path=" + classes,
                "-Dloader.main=lab.modern.ModernApp",
                "-cp",
                jar.toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
                "--spring.main.sources=" + ModernProbe.class.getName(),
                "--server.port=0",
                "--spring.datasource.url=" + Db.URL))) {
      String answer = modern.ask("save");
      check("reference row written by QuoteStore.save", "saved", answer);
      String reference = times("quote_id = 1");

      long inserts = statements("INSERT"), commits = statements("COMMIT");
      var a = ask(modern, "import 10500 -1 0");
      check("10500 good lines: importAll returns 10500", "returned 10500", a[0]);
      check("   10500 rows of quote 7 in the table", "10500", rows("quote_id = 7"));
      check(
          "   11 INSERT statements, so 1000 rows each",
          "11",
          "" + (statements("INSERT") - inserts));
      check("   11 commits, one per batch", "11", "" + (statements("COMMIT") - commits));
      check(
          "   never more than 1000 lines read but not committed (" + a[2] + ")",
          true,
          number(a[2]) <= 1000);
      check("   lines already written can be collected (" + a[3] + ")", true, number(a[3]) <= 20);
      check("   no connection is held while a line is read", "0 connections", a[4]);
      check(
          "   the times are the ones QuoteStore.save writes",
          reference,
          times("quote_id = 7 and flight_no = 'F0'"));
      check(
          "   every column is right",
          "10500",
          rows(
              "quote_id = 7 and supplier = 'alpha' and carrier = 'Cathay' and cabin = 'ECONOMY' and"
                  + " currency = 'CNY' and price = 100 + substring(flight_no, 2) % 1000 and"
                  + " if(substring(flight_no, 2) % 2 = 0, baggage = '20kg', baggage is null)"));

      Db.sql("delete from lesson_33.quote_offer");
      a = ask(modern, "import 5000 2500 0");
      check(
          "line 2501 is bad: OfferImportException, committed() is 2000",
          "OfferImportException 2000",
          a[0]);
      check("   2000 rows stay, nothing of the bad batch", "2000", rows("quote_id = 7"));
      check("   it did not read on after the bad batch (" + a[1] + ")", "3000 read", a[1]);
      a = ask(modern, "import 5000 -1 2000");
      check("the file is repaired, skip = 2000: returns 5000", "returned 5000", a[0]);
      check("   5000 rows in the table", "5000", rows("quote_id = 7"));
      check(
          "   none twice, none missing",
          "5000",
          Db.value("select count(distinct flight_no) from lesson_33.quote_offer"));

      Db.sql("delete from lesson_33.quote_offer");
      a = ask(modern, "import 6000 4500 2000");
      check(
          "skip = 2000, line 4501 is bad: committed() is 4000, counted from the first line",
          "OfferImportException 4000",
          a[0]);
      check("   lines 2001 to 4000 are in the table", "2000", rows("quote_id = 7"));

      Db.sql("delete from lesson_33.quote_offer");
      inserts = statements("INSERT");
      check("no lines: returns 0", "returned 0", ask(modern, "import 0 -1 0")[0]);
      check("   and sends no INSERT", "0", "" + (statements("INSERT") - inserts));
      a = ask(modern, "tx 10 -1 0");
      check("the caller has a transaction: refused", "IllegalTransactionStateException", a[0]);
      check("   before the first line is read", "0 read", a[1]);
      check("   nothing is written", "0", rows("quote_id = 7"));
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED modern did not answer: "
              + e.toString().lines().filter(l -> !l.isBlank()).limit(40).toList());
    } finally {
      try (var files = Files.walk(classes)) {
        for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    return failed == 0 ? 0 : 1;
  }

  /** Outcome, lines read, most lines read ahead, lines still in memory, connections in use. */
  static String[] ask(Proc modern, String command) {
    var answer = modern.ask(command).split(" \\| ");
    return answer.length == 5 ? answer : new String[] {answer[0], "?", "-1", "-1", "?"};
  }

  static long number(String answer) {
    long n = Long.parseLong(answer.split(" ")[0]);
    return n < 0 ? Long.MAX_VALUE : n;
  }

  static String rows(String where) {
    return Db.value("select count(*) from lesson_33.quote_offer where " + where);
  }

  static String times(String where) {
    return Db.value(
        "select concat(depart_at, ' ', valid_until) from lesson_33.quote_offer where "
            + where
            + " limit 1");
  }

  /** Counted by MySQL for the database lesson_33 only. */
  static long statements(String kind) {
    return Long.parseLong(
        Db.value(
            "select coalesce(sum(count_star), 0) from"
                + " performance_schema.events_statements_summary_by_digest where schema_name ="
                + " 'lesson_33' and digest_text like '"
                + kind
                + "%'"));
  }

  static void check(String what, Object expected, Object actual) {
    boolean ok = expected.equals(actual);
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok     " : "FAILED ")
            + what
            + (ok ? "" : "\n         expected " + expected + "\n         got      " + actual));
  }
}
