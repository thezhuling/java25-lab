package lab.db;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/// Lesson 35. The timeouts run in the first round only.
///
/// - LAB_SMALL=1 runs one round instead of three.
/// - LAB_CHECK=modern/target/modern.jar checks the exercise, with LAB_BLIND=1 it shows five faults
///   without naming them.
public class Main {
  static final Set<Process> children = ConcurrentHashMap.newKeySet();
  static final Map<String, Map<String, List<String>>> all = new LinkedHashMap<>();
  static int port;

  public static void main(String[] args) throws Exception {
    long begin = System.nanoTime();
    var guess = System.getenv("LAB_GUESS");
    if (guess != null) System.exit(lab.db.check.Blind.grade(System.getenv("LAB_BLIND"), guess));
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              children.forEach(Process::destroyForcibly);
              try {
                Mysql.remove();
              } catch (Exception e) {
                System.out.println("REMOVE IT YOURSELF: docker rm -f -v " + Mysql.NAME + "  " + e);
              }
            }));
    port = Mysql.freePort();
    Mysql.create(port);
    Mysql.ready(port);
    var check = System.getenv("LAB_CHECK");
    if (check != null) System.exit(lab.db.check.ModernCheck.run(Path.of(check), port));

    data();
    load("load average before");
    var silent = silent();
    int rounds = System.getenv("LAB_SMALL") == null ? 3 : 1;
    theory();
    for (int round = 1; round <= rounds; round++) {
      System.out.printf("%n==== round %d of %d%n", round, rounds);
      var together = new ArrayList<Child>();
      for (var v : List.of("leak", "hold", "traffic", "lock"))
        together.add(new Child(v, Load.class, v, "" + port));
      together.add(new Child("commit", Commit.class, "" + port));
      for (var c : together) c.finish(round);
      together.clear();
      if (round == 1) limits(together); // they answer yes or no, there is no range to compare
      new Child("slow", Load.class, "slow", "" + port).finish(round);
      new Child("stop", Load.class, "stop", "" + port).finish(round);
      new Child("kill", Load.class, "kill", "" + port).finish(round);
    }
    summary();
    System.out.println(
        "P8 network silent, no socketTimeout, one query since the start: " + silent.get());
    load("load average after");
    System.out.printf("total %.0f s%n", (System.nanoTime() - begin) / 1e9);
    System.exit(0);
  }

  static void limits(List<Child> together) throws Exception {
    for (int i = 0; i < Timeouts.LAYERS.size(); i++)
      together.add(
          new Child(
              "limit: " + List.copyOf(Timeouts.LAYERS.keySet()).get(i),
              Timeouts.class,
              "" + port,
              "" + i));
    for (var c : together) c.finish(1);
    // what the clients gave up is still running, and the next one needs the CPU
    for (var id :
        Mysql.rows(port, "select id from performance_schema.processlist where db like 'limit%'"))
      try {
        Mysql.sql(port, "kill " + id);
      } catch (java.sql.SQLException e) {
        // it ended by itself
      }
  }

  /** A connection without socketTimeout whose network goes silent, watched during the whole run. */
  static Supplier<String> silent() throws Exception {
    var proxy = new Proxy(port);
    var url = "jdbc:mysql://127.0.0.1:" + proxy.port() + "/" + Mysql.OPTIONS;
    var c = DriverManager.getConnection(url, "root", "lab");
    c.createStatement().execute("select 1");
    long t = System.nanoTime();
    proxy.silent = true;
    var end = new AtomicReference<String>();
    Thread.ofVirtual()
        .start(() -> {
          String how = "ok";
          try {
            c.createStatement().execute("select 2");
          } catch (Exception e) {
            how = Errors.line(e);
          }
          end.set("%.0f s, %s".formatted((System.nanoTime() - t) / 1e9, how));
        });
    return () ->
        end.get() != null
            ? end.get()
            : "still waiting after %.0f s".formatted((System.nanoTime() - t) / 1e9);
  }

  static void theory() throws Exception {
    double scan = 0;
    try (var c = Mysql.open(port);
        var s = c.createStatement()) {
      s.execute("set optimizer_switch = 'use_invisible_indexes=off'");
      for (int i = 0; i < 6; i++) {
        long t = System.nanoTime();
        s.executeQuery("select max(price) from lab.fare ignore index (route) where route = 7");
        if (i > 0) scan += (System.nanoTime() - t) / 5e6;
      }
    }
    int cores = Runtime.getRuntime().availableProcessors();
    System.out.printf(
        """
        Theory, pool %d, connectionTimeout %d ms, %d requests per second, 25 ms per connection:
          normal   %d x 0.025 = 2.5 busy, the limit is %d / 0.025 = 400 per second
          leak     10 per second are lost: 10 / 10 = 1 s until all are gone, a bit less, 2.5 are in use
          hold     225 ms each: %d / 0.225 = 44 per second, 56 per second too many
          traffic  700 per second arrive, at most 400 get done
          slow     one scan alone takes %.0f ms, %d cores: at best min(%d, %d) / %.3f = %.0f per second
          lock     nobody gets done: 0 per second, 10 busy after 10 / 100 = 0.1 s
          pending  at most about arrivals x 1 s, then they time out
          restart  a failed connect sleeps 10 ms, then 20, 40 ... at most 5 s. So the next attempt comes
                   about as long after MySQL is back as it was away, or sooner
        """,
        Load.POOL,
        Load.TIMEOUT,
        Load.RATE,
        Load.RATE,
        Load.POOL,
        Load.POOL,
        scan,
        cores,
        Load.POOL,
        cores,
        scan / 1000,
        Math.min(Load.POOL, cores) / (scan + 25) * 1000);
  }

  static void data() throws Exception {
    var sql =
        new ArrayList<>(
            List.of(
                "create database lab",
                "create table lab.fare (id int primary key auto_increment, route int not null,"
                    + " price decimal(12,2) not null)",
                "set session cte_max_recursion_depth = 2000000",
                "insert into lab.fare (route, price) with recursive n (i) as (select 1 union all"
                    + " select i + 1 from n where i < 1000000) select i % 200000, 500 + i % 997"
                    + " from n",
                "alter table lab.fare add index route (route)",
                "analyze table lab.fare"));
    var names = new ArrayList<>(List.of("leak", "hold", "traffic", "lock", "slow", "stop", "kill"));
    names.add("commit");
    names.replaceAll(n -> "app_" + n);
    for (int i = 0; i < Timeouts.LAYERS.size(); i++) names.add("limit_" + i);
    for (var db : names)
      sql.addAll(
          List.of(
              "create database " + db,
              "create table " + db + ".seat (id int primary key, sold int not null)",
              "insert into " + db + ".seat select id, 0 from lab.fare where id <= 1000",
              "create table " + db + ".note (id int, text varchar(40))",
              "create table " + db + ".tiny (id int primary key, price int not null)",
              "insert into " + db + ".tiny select id, id from lab.fare where id <= 5000",
              "create view "
                  + db
                  + ".slow_fare as select id, price from "
                  + db
                  // not sleep(50): interrupted, it returns 1 and the query succeeds
                  + ".seat s join (select 1 price) p where (select count(*) from "
                  + db
                  + ".tiny where sleep(0.01) = 0) > 0"));
    Mysql.sql(port, sql.toArray(String[]::new));
  }

  /** The values of all rounds side by side, unaveraged. */
  static void summary() {
    System.out.println("\n==== all rounds, one value per round");
    all.forEach((variant, values) -> {
      System.out.println(LABELS.getOrDefault(variant, "P8 P9") + "  " + variant);
      values.forEach((name, v) -> {
        boolean same = v.stream().distinct().count() == 1;
        System.out.printf(
            "      %-40s %s%n",
            name, same && v.size() > 1 ? "always " + v.getFirst() : String.join("  /  ", v));
      });
    });
    if (all.get("leak").get("leak warnings").size() == 1) return; // one round compares nothing
    var before = "usage mean ms before";
    var during = "usage mean ms during the fault";
    for (var v : List.of("leak", "traffic", "hold", "slow"))
      compare("P1 P2 P3 usage mean ms, " + v + ", before and during", v, before, v, during);
    for (var n : List.of("ms until MySQL answers again", "ms until the last failure"))
      compare("P6 " + n + ", stop and kill", "stop", n, "kill", n);
  }

  static final Map<String, String> LABELS =
      Map.of(
          "leak", "P1 P4", "hold", "P2 P4", "traffic", "P2 P4", "lock", "P3 P4", "slow", "P3 P4",
          "stop", "P5 P6", "kill", "P5 P6", "commit", "P7");

  static void compare(String what, String one, String name, String two, String otherName) {
    var a = range(all.get(one).get(name));
    var b = range(all.get(two).get(otherName));
    if (a == null || b == null) return;
    System.out.printf(
        "%s: %.0f-%.0f and %.0f-%.0f, %s%n",
        what,
        a[0],
        a[1],
        b[0],
        b[1],
        a[0] <= b[1] && b[0] <= a[1]
            ? "the ranges overlap, no difference"
            : Math.max(a[0], b[0]) - Math.min(a[1], b[1]) <= 2 // measured in whole ms
                ? "2 ms or less apart, no difference"
                : "apart");
  }

  /** Null when a round has no number, for example "never recovered". */
  static double[] range(List<String> values) {
    try {
      var x = values.stream().mapToDouble(Double::parseDouble).sorted().toArray();
      return new double[] {x[0], x[x.length - 1]};
    } catch (NumberFormatException e) {
      return null;
    }
  }

  static void load(String what) {
    System.out.printf(
        "%s %.2f%n", what, ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }

  /** A child JVM. Lines with T are the story, lines with V are values that rounds compare. */
  static class Child {
    final String name;
    final Process process;
    final List<String> lines = new ArrayList<>();
    final Thread reader;

    Child(String name, Class<?> main, String... args) throws Exception {
      this.name = name;
      var command =
          new ArrayList<>(
              List.of(
                  Path.of(System.getProperty("java.home"), "bin/java").toString(),
                  "-Xmx256m",
                  "-cp",
                  System.getProperty("java.class.path"),
                  main.getName()));
      command.addAll(Arrays.asList(args));
      process = new ProcessBuilder(command).redirectErrorStream(true).start();
      children.add(process);
      reader = Thread.ofVirtual().start(() -> process.inputReader().lines().forEach(lines::add));
    }

    void finish(int round) throws Exception {
      process.waitFor();
      reader.join();
      children.remove(process);
      if (!lines.contains("R done"))
        throw new IllegalStateException(name + " failed\n" + String.join("\n", lines));
      var label = LABELS.getOrDefault(name, "P8 P9");
      if (round == 1 && lines.stream().anyMatch(l -> l.startsWith("T "))) {
        System.out.printf("%n%s  %s, second by second (round 1)%n", label, name);
        for (var l : lines) if (l.startsWith("T ")) System.out.println("  " + l.substring(2));
      }
      var values = all.computeIfAbsent(name, n -> new LinkedHashMap<>());
      for (var l : lines)
        if (l.startsWith("V ")) {
          int bar = l.indexOf('|');
          values
              .computeIfAbsent(l.substring(2, bar), n -> new ArrayList<>())
              .add(l.substring(bar + 1));
        }
    }
  }
}
