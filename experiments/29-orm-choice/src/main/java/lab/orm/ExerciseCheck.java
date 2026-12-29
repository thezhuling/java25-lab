package lab.orm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lab.orm.check.ModernProbe;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 29-orm-choice
/// ```
///
/// Starts modern on a random port with the database lesson_29, which is dropped afterwards.
class ExerciseCheck {
  static int failed;

  static void run(Path jar, Database db) throws Exception {
    db.run(
        "drop table lesson_29.quote_offer, lesson_29.quote",
        """
        create table lesson_29.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_29.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """,
        "insert into lesson_29.quote (id, origin, destination, depart_date, adults) values"
            + " (1,'HKG','SIN','2031-07-01',1), (2,'HKG','BKK','2031-07-02',1),"
            + " (3,'HKG','SIN','2031-07-03',2), (4,'HKG','SIN','2031-07-04',1)",
        "insert into lesson_29.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, depart_at, valid_until) values"
            + " (1,'alpha','CX1','Cathay','ECONOMY',900.50,'CNY',now(),now()),"
            + " (1,'beta','CX2','Cathay','ECONOMY',800.25,'CNY',now(),now()),"
            + " (3,'gamma','SQ1','Singapore','ECONOMY',1200,'CNY',now(),now()),"
            + " (2,'alpha','TG1','Thai','ECONOMY',1,'CNY',now(),now())");
    var classes = Files.createTempDirectory("probe");
    var target = classes.resolve(ModernProbe.class.getName().replace('.', '/') + ".class");
    Files.createDirectories(target.getParent());
    try (var in = ModernProbe.class.getResourceAsStream("ModernProbe.class")) {
      Files.copy(in, target);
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
                "--spring.datasource.url=" + Database.URL + Database.NAME + Database.OPTIONS,
                "--spring.datasource.hikari.maximum-pool-size=1",
                "--spring.datasource.hikari.minimum-idle=1"))) {
      db.awaitPool(1);
      check("open-in-view is off", "open-in-view=false", modern.hello);
      check("the default RouteSummaries is the JPA one", "true", modern.ask("default"));
      for (var bean : List.of("jpaRouteSummaries", "clientRouteSummaries")) {
        String all =
            "[RouteSummary[id=4, departDate=2031-07-04, offers=0, lowest=null], RouteSummary[id=3,"
                + " departDate=2031-07-03, offers=1, lowest=1200.00], RouteSummary[id=1,"
                + " departDate=2031-07-01, offers=2, lowest=800.25]]";
        check(
            bean + ": newest first, a quote without offers is there too",
            all,
            modern.ask(bean + " HKG SIN 10"));
        check(
            bean + ": limit",
            all.replaceAll(", RouteSummary\\[id=1,.*", "]"),
            modern.ask(bean + " HKG SIN 2"));
        check(bean + ": unknown route", "[]", modern.ask(bean + " XXX SIN 10"));
        db.reset();
        modern.ask(bean + " HKG SIN 10");
        check(bean + ": commands per call", "1 (1 select)", db.commands().toString());
        check(
            bean + ": the database does the grouping",
            "true",
            ""
                + db.texts().stream()
                    .anyMatch(t ->
                        t.toLowerCase().contains("count(") && t.toLowerCase().contains("min(")));
      }
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED modern did not answer: "
              + e.getMessage().lines().filter(l -> !l.isBlank()).limit(40).toList());
    } finally {
      for (var p = target; !p.equals(classes.getParent()); p = p.getParent()) Files.delete(p);
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    if (failed > 0) System.exit(1);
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
