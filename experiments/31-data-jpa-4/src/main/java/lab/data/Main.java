package lab.data;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Lesson 31: Spring Data JPA 4. Needs the MySQL of bin/up; creates the database lesson_31 and drops
 * it. Measure with bin/lock bin/lesson 31-data-jpa-4. LAB_SMALL=1 only checks that the program
 * works. LAB_OPTIONAL=1 runs parts 6 and 7 instead, which measure no times: AOT repositories and
 * open-in-view. LAB_CHECK=modern/target/modern.jar checks the exercise instead.
 */
public class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL")),
      OPTIONAL = "1".equals(System.getenv("LAB_OPTIONAL"));
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath(),
      TARGET = JAR.getParent();
  static final int POOL = 10;
  static final long START = System.nanoTime();

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      Child.run(args);
      return;
    }
    var check = System.getenv("LAB_CHECK");
    int status = 0;
    try (var db = new Database()) {
      if (check != null && !check.isBlank())
        status = ExerciseCheck.run(Path.of(check).toAbsolutePath(), db);
      else {
        if (SMALL) System.out.println("LAB_SMALL: functional check, the times mean nothing");
        load("before");
        if (!OPTIONAL) {
          commands(db);
          elapsed();
          findById(db);
          elapsed();
          Versions.run(db);
          elapsed();
        }
        if (OPTIONAL || SMALL) {
          aot(db);
          openInView(db);
          elapsed();
        }
        load("after");
      }
    }
    System.exit(status);
  }

  static void load(String when) {
    System.out.printf(
        "load average %s: %.1f, %d cores%n",
        when,
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage(),
        Runtime.getRuntime().availableProcessors());
  }

  static void elapsed() {
    System.out.printf("--- %d s since the start%n", (System.nanoTime() - START) / 1_000_000_000);
  }

  static Proc boot42(String... options) throws Exception {
    var command = new ArrayList<>(List.of("-Xmx512m"));
    var program = new ArrayList<String>();
    for (var o : options) (o.startsWith("-D") ? command : program).add(o);
    command.addAll(List.of("-jar", JAR.toString(), "child"));
    command.addAll(program);
    return new Proc(command);
  }

  // --- 1. what is sent

  static void commands(Database db) throws Exception {
    System.out.println("\n=== 1. Commands that arrive at MySQL, Boot 4.2.1, all defaults");
    db.seed();
    try (var child = boot42()) {
      db.awaitPool(POOL);
      var labels = new LinkedHashMap<String, String>();
      labels.put("default", "findById as it is");
      labels.put("supports", "findById redeclared with SUPPORTS");
      labels.put("derived", "findByCode, derived, no annotation");
      labels.put("written", "@Query, no annotation");
      labels.put("exists", "existsById as it is");
      labels.put("inside", "SUPPORTS, but the caller has a read-only transaction");
      for (var l : labels.entrySet()) {
        child.ask(l.getKey()); // first use may cost extra
        db.reset();
        child.ask(l.getKey());
        var c = db.commands();
        System.out.printf("P1 %-54s %d commands: %s%n", l.getValue(), c.all(), c.kinds());
        if (l.getKey().equals("default"))
          System.out.println(
              "   in this order: "
                  + String.join(" | ", db.texts())
                      .replaceAll("select .*? where", "select ... where"));
      }
      System.out.println("\nP7 ten pieces of code, SQL only (select, insert, update, delete)");
      int number = 0;
      for (var s : new Snippets(null, null).all.values()) {
        db.seed();
        db.reset();
        child.ask("snippet " + ++number);
        var c = db.commands();
        System.out.printf(
            "P7 %2d  %-16s %-52s %d SQL, %d commands in all%n",
            number,
            s.transaction() ? "in a transaction" : "no transaction",
            s.code(),
            c.sql(),
            c.all());
        if ("1".equals(System.getenv("LAB_SQL")))
          db.texts().forEach(t -> System.out.println("         " + t));
      }
    }
  }

  // --- 2. what it costs

  static void findById(Database db) throws Exception {
    int rounds = SMALL ? 1 : 5, warm = SMALL ? 300 : 4000, measure = SMALL ? 200 : 1200;
    System.out.printf(
        "%n=== 2. findById, calls per second of %d virtual threads, pool %d, %d rounds of %d ms"
            + " after %d ms of warm-up%n",
        Child.THREADS, POOL, rounds, measure, warm);
    db.seed();
    var result = new LinkedHashMap<String, List<Double>>();
    var children = new LinkedHashMap<String, Proc>();
    try {
      for (var v : List.of("default", "supports")) {
        children.put(v, boot42());
        result.put(v, new ArrayList<>());
        children.get(v).ask("load " + v + " " + warm);
      }
      double trip = Double.parseDouble(children.get("default").ask("ping"));
      System.out.printf(
          "in theory: a round trip takes %.0f µs when nothing else runs. If only round trips count:"
              + " %d / (6 x %.0f µs) = %.0f per second, %d / %.0f µs = %.0f per second, a factor of"
              + " 6%n",
          trip, POOL, trip, POOL * 1e6 / 6 / trip, POOL, trip, POOL * 1e6 / trip);
      for (int r = 0; r < rounds; r++) {
        var order = new ArrayList<>(children.keySet());
        if (r % 2 == 1) Collections.reverse(order);
        for (var v : order)
          result.get(v).add(Double.parseDouble(children.get(v).ask("load " + v + " " + measure)));
      }
    } finally {
      for (var c : children.values()) c.close();
    }
    result.forEach((v, raw) -> System.out.printf("P2 %-9s %s%n", v, Stats.text(raw)));
    System.out.println(
        "P2 SUPPORTS against the default: "
            + Stats.compare(result.get("supports"), result.get("default")));
  }

  // --- optional

  static void aot(Database db) throws Exception {
    System.out.println("\n=== 6. optional: AOT repositories, Boot 4.2.1");
    db.seed();
    var source = TARGET.resolve("spring-aot/main/sources/lab/data/FaresImpl__AotRepository.java");
    if (Files.exists(source)) {
      var lines = Files.readAllLines(source);
      System.out.println(
          "P8 process-aot has generated "
              + TARGET.relativize(source)
              + ", "
              + lines.size()
              + " lines. findById in it: "
              + lines.stream().anyMatch(l -> l.contains(" findById("))
              + ". One method:");
      int from = 0;
      while (!lines.get(from).contains(" findByCode(")) from++;
      for (int i = from; i == from || !lines.get(i - 1).equals("  }"); i++)
        System.out.println("   " + lines.get(i));
    } else System.out.println("P8 NOT GENERATED " + source);
    for (var option : List.of("", "-Dspring.aot.enabled=true"))
      try (var child = option.isEmpty() ? boot42() : boot42(option)) {
        System.out.printf(
            "P8 started %-28s findByCode runs in: %s; findById runs in: %s%n",
            option.isEmpty() ? "normally," : "with " + option + ",",
            child.ask("generated derived"),
            child.ask("generated default"));
      }
  }

  static void openInView(Database db) throws Exception {
    System.out.println(
        "\n"
            + "=== 7. optional: connections in use while a request waits for something else after"
            + " its query");
    db.seed();
    for (var view : List.of("true", "false"))
      try (var child =
              boot42(
                  "--spring.main.web-application-type=servlet",
                  "--server.port=0",
                  "--spring.jpa.open-in-view=" + view);
          var http = HttpClient.newHttpClient()) {
        var port = child.ask("port");
        for (var which : List.of("default", "fast")) {
          var answer =
              http.send(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + port + "/" + which + "/1"))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
          System.out.printf(
              "P9 open-in-view=%-5s findById %-13s %s in use%n",
              view, which.equals("fast") ? "with SUPPORTS" : "as it is", answer.body());
        }
      }
  }
}
