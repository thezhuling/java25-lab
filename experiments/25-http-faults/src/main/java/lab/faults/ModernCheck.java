package lab.faults;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 25-http-faults
/// ```
///
/// With LAB_BLIND=1 it shows five faults without naming them. This tells how many you got right:
///
/// ```
/// LAB_BLIND=[number it printed] LAB_GUESS=late,drip,...
/// ```
///
/// Needs the MySQL of bin/up, uses its own database lesson_25 there and drops it afterwards.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final List<String> NAMES = List.of("alpha", "beta", "gamma");
  static final int SEARCHES = 200, SLOTS = 48;

  /** 3.5 s for the group, the rest for saving 200 quotes at once and for the way back. */
  static final int IN_TIME = 4200;

  static int failed =
      1; // until the last check is done, so that an exception never looks like a pass

  record Answer(int status, String body, long ms) {
    /** What the response says about one supplier, whatever the order of the fields. */
    String of(String name) {
      for (var m = Pattern.compile("\\{[^{}]*\"status\"[^{}]*}").matcher(body); m.find(); )
        if (m.group().contains('"' + name + '"'))
          return m.group().replaceAll(".*\"status\"\\s*:\\s*\"(\\w+)\".*", "$1");
      return "missing";
    }

    boolean ok(String name) {
      return status == 200 && of(name).equals("NO_OFFERS");
    }
  }

  static void run(Path jar) throws Exception {
    String blind = System.getenv("LAB_BLIND"), guess = System.getenv("LAB_GUESS");
    long seed =
        blind == null
            ? 0
            : Long.parseLong(blind) == 1
                ? 1000 + new Random().nextInt(9000)
                : Long.parseLong(blind);
    if (blind != null && guess != null) {
      Blind.grade(seed, guess);
      return;
    }
    sql("drop database if exists lesson_25", "create database lesson_25");
    var dir = Files.createTempDirectory("lab-modern");
    try (var suppliers = new Supplier()) {
      var extract =
          new ProcessBuilder(
                  Proc.java(),
                  "-Djarmode=tools",
                  "-jar",
                  jar.toAbsolutePath().toString(),
                  "extract",
                  "--force",
                  "--destination",
                  dir.toString())
              .redirectErrorStream(true)
              .start();
      var out = new String(extract.getInputStream().readAllBytes());
      if (extract.waitFor() != 0) throw new IllegalStateException(out);
      var command =
          List.of(
              Proc.java(),
              "-Xmx512m",
              "-Duser.timezone=Asia/Shanghai",
              "-cp",
              dir.resolve(jar.getFileName()) + File.pathSeparator + dir.resolve("lib") + "/*",
              "lab.modern.ModernApp",
              "--server.port=0",
              "--supplier.url=http://127.0.0.1:" + suppliers.port(),
              "--supplier.allowed-addresses=127.0.0.1",
              "--supplier.max-concurrency=" + SLOTS,
              "--quotes.max-concurrent=1000",
              "--spring.datasource.url=" + MYSQL + "lesson_25" + OPTIONS,
              "--spring.jpa.hibernate.ddl-auto=create",
              "--management.tracing.export.enabled=false",
              "--logging.level.lab.modern=debug");
      try (var modern = new Proc(command).ready()) {
        for (int i = 0; i < 20; i++) search(modern); // warm up
        if (blind != null) Blind.show(modern, suppliers, seed);
        else checks(modern, suppliers);
        failed--;
      }
    } finally {
      sql("drop database if exists lesson_25");
      try (var files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
      }
      if (blind == null) System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
    }
    System.exit(failed == 0 ? 0 : 1);
  }

  static void checks(Proc modern, Supplier suppliers) throws Exception {
    together(modern, SEARCHES); // the first crowd is slower
    suppliers.most.set(0);
    suppliers.latency = 200;
    var healthy = together(modern, SEARCHES / 2);
    suppliers.heal();
    verdict(
        healthy.stream().allMatch(a -> NAMES.stream().allMatch(a::ok)),
        "nobody is slow, " + SEARCHES / 2 + " searches at once: all complete",
        states(healthy));
    verdict(
        suppliers.most.get() == SLOTS,
        "    the suppliers together see "
            + suppliers.most
            + " calls at a time, "
            + SLOTS
            + " are allowed",
        "");
    for (var name : NAMES) {
      suppliers.victim = "/" + name;
      suppliers.latency = Supplier.STUCK;
      var all = together(modern, SEARCHES);
      suppliers.heal();
      var others = NAMES.stream().filter(n -> !n.equals(name)).toList();
      long slowest = all.stream().mapToLong(Answer::ms).max().orElseThrow();
      verdict(
          all.stream().allMatch(a -> others.stream().allMatch(a::ok)),
          name
              + " does not answer, "
              + SEARCHES
              + " searches at once: "
              + String.join(" and ", others)
              + " are fine in all of them",
          states(all));
      verdict(
          all.stream().allMatch(a -> a.of(name).equals("FAILED")),
          "    " + name + " is FAILED",
          states(all));
      verdict(
          slowest < IN_TIME,
          "    the slowest search took " + slowest + " ms, " + IN_TIME + " are allowed",
          "");
      Supplier.sleep(500);
      var after = search(modern);
      verdict(
          NAMES.stream().allMatch(after::ok) && after.ms < 1000,
          "    " + name + " is back: the next search is complete",
          after);
    }
  }

  static String states(List<Answer> all) {
    var counted = new TreeMap<String, Integer>();
    for (var a : all)
      if (a.status != 200) counted.merge("HTTP " + a.status, 1, Integer::sum);
      else for (var n : NAMES) counted.merge(n + " " + a.of(n), 1, Integer::sum);
    return counted.toString();
  }

  static List<Answer> together(Proc modern, int searches) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      Callable<Answer> one = () -> search(modern);
      var answers = new ArrayList<Answer>();
      for (Future<Answer> f : executor.invokeAll(Collections.nCopies(searches, one)))
        answers.add(f.get());
      return answers;
    }
  }

  static Answer search(Proc modern) throws Exception {
    long t = System.nanoTime();
    var r =
        modern.post(
            "/quotes",
            "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}");
    return new Answer(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
  }

  static void sql(String... statements) throws Exception {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   " + seen));
  }

  /** Five faults in a random order, each only by what an operator can see. */
  static class Blind {
    static final List<String> FAULTS = List.of("late", "drip", "silent", "reset", "error");
    static final Pattern EXCEPTION =
        Pattern.compile("(?m)^(?:Caused by: )?(?:[a-z]\\w*\\.)+([A-Z][\\w$]*)(: .*)?$");

    static List<String> order(long seed) {
      var order = new ArrayList<>(FAULTS);
      Collections.shuffle(order, new Random(seed));
      return order;
    }

    static void show(Proc modern, Supplier suppliers, long seed) throws Exception {
      var random = new Random(seed + 1);
      int label = 'A';
      for (var fault : order(seed)) {
        var name = NAMES.get(random.nextInt(3));
        System.out.printf(
            "%n== %c: %s is in trouble for 3 s, 20 searches per second%n", label++, name);
        together(modern, 15);
        Supplier.sleep(300);
        suppliers.victim = "/" + name;
        int before = Files.readString(modern.log).length();
        switch (fault) {
          case "late" -> suppliers.latency = Supplier.STUCK;
          case "drip" -> suppliers.drips = true;
          case "silent" -> suppliers.freezeOpen();
          case "reset" -> suppliers.resetOpen();
          default -> suppliers.status = 503;
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
          var answers = new ArrayList<Future<Answer>>();
          Future<?> threads = null;
          Future<String> probe = null;
          long begin = System.nanoTime();
          for (int i = 0; i < 60; i++) {
            Supplier.sleep(i * 50 - (System.nanoTime() - begin) / 1_000_000);
            answers.add(executor.submit(() -> search(modern)));
            if (i == 16) threads = executor.submit(modern::threads);
            if (i == 20) probe = executor.submit(() -> probe(suppliers.port(), name));
          }
          for (int from = 0; from < 60; from += 10) {
            int failures = 0;
            long slowest = 0;
            for (var f : answers.subList(from, from + 10)) {
              if (!f.get().ok(name)) failures++;
              slowest = Math.max(slowest, f.get().ms);
            }
            System.out.printf(
                "   searches sent at %.1f to %.1f s: %s failed in %2d of 10, slowest %d ms%n",
                from / 20.0, from / 20.0 + .5, name, failures, slowest);
          }
          System.out.println("   threads after 0.8 s   " + threads.get());
          System.out.println("   a request by hand     " + probe.get());
          var counted = new TreeMap<String, Integer>();
          var log = Files.readString(modern.log).substring(before);
          for (var m = EXCEPTION.matcher(log); m.find(); )
            counted.merge(
                m.group(1)
                    + (m.group(2) == null
                        ? ""
                        : m.group(2).replaceAll("\\d{3,}", "N").replaceAll("(.{110}).+", "$1...")),
                1,
                Integer::sum);
          if (counted.isEmpty())
            System.out.println(
                "   log                   no exception, does modern still log its failures on"
                    + " debug?");
          counted.forEach((k, n) -> System.out.printf("   log %4d x %s%n", n, k));
        }
        suppliers.heal();
        Supplier.sleep(500);
      }
      System.out.println(
          "\nWhich is which? "
              + String.join(", ", FAULTS)
              + ": late = headers late, drip = body in drips, silent = open connections went"
              + " silent, reset = open connections are reset, error = 503");
      System.out.println(
          "LAB_BLIND="
              + seed
              + " LAB_GUESS=your,five,words,in,order LAB_CHECK=modern/target/modern.jar bin/lesson"
              + " 25-http-faults");
    }

    /** Like curl: a new connection, straight to the supplier. */
    static String probe(int port, String name) {
      var path =
          name.equals("gamma")
              ? "/gamma/soap"
              : "/" + name + "/search?from=HKG&to=TPE&date=2027-03-01";
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
              .timeout(Duration.ofSeconds(3));
      if (name.equals("gamma")) request.POST(HttpRequest.BodyPublishers.ofString("x"));
      long t = System.nanoTime();
      try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
        var r = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        long headers = (System.nanoTime() - t) / 1_000_000;
        r.body().readAllBytes();
        return "status "
            + r.statusCode()
            + ", headers after "
            + headers
            + " ms, all of it after "
            + (System.nanoTime() - t) / 1_000_000
            + " ms";
      } catch (Exception e) {
        return e.getClass().getSimpleName()
            + " after "
            + (System.nanoTime() - t) / 1_000_000
            + " ms";
      }
    }

    static void grade(long seed, String guess) {
      var order = order(seed);
      var words = List.of(guess.trim().split("[,\\s]+"));
      int right = 0;
      for (int i = 0; i < order.size(); i++) {
        var said = i < words.size() ? words.get(i) : "nothing";
        boolean ok = said.equals(order.get(i));
        if (ok) right++;
        System.out.printf(
            "%c  you said %-8s it was %-8s %s%n",
            'A' + i, said, order.get(i), ok ? "right" : "WRONG");
      }
      System.out.println(right + " of " + order.size());
    }
  }
}
