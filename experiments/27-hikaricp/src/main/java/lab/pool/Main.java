package lab.pool;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Lesson 27: how large should the connection pool be? Needs the MySQL of bin/up; creates the
 * database lesson_27 and drops it. Measure with bin/lock bin/lesson 27-hikaricp. LAB_SMALL=1 only
 * checks that the program works. LAB_CHECK=modern/target/modern.jar checks the exercise instead.
 */
public class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final int ROUNDS = SMALL ? 1 : 3, REQUESTS = SMALL ? 60 : 300;
  static final int RATE = 150, SECONDS = SMALL ? 2 : 5;
  static final int CORES = Runtime.getRuntime().availableProcessors();
  static final List<Integer> SIZES = List.of(5, 10, 50);

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    boolean check = System.getenv("LAB_CHECK") != null && !System.getenv("LAB_CHECK").isBlank();
    int status = 0;
    try {
      if (check) status = ModernCheck.run(Path.of(System.getenv("LAB_CHECK")).toAbsolutePath());
      else {
        if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
        load("before");
        Db.create();
        burst("waiting", Db.WAITING);
        burst("computing", Db.COMPUTING);
        steady();
        System.out.println("\n=== 4. optional: what a gauge misses, idle connections, versions");
        child("7.1.0", "Child", "gauge", "10").forEach(System.out::println);
        child("7.1.0", "Lifetimes").stream()
            .map(l -> l.contains(" WARN ") ? "   log: " + l.substring(l.indexOf("WARN")) : l)
            .filter(l -> l.startsWith("P8") || l.startsWith("   log"))
            .forEach(System.out::println);
        for (var version : List.of("4.0.3", "7.1.0"))
          child(version, "Versions", version).stream()
              .filter(l -> l.startsWith("P9"))
              .forEach(System.out::println);
        load("after");
      }
    } finally {
      Db.drop();
    }
    if (!check) System.out.printf("total %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
    System.exit(status);
  }

  // --- 1 and 2: everybody at once

  static void burst(String kind, String sql) throws Exception {
    boolean waiting = kind.equals("waiting");
    System.out.printf(
        "%n=== %s. %d requests at once, %s%n    %s%n",
        waiting ? "1" : "2",
        REQUESTS,
        waiting ? "the SQL only waits" : "the SQL only computes",
        sql);
    double alone = waiting ? Db.SLEEP_MS : Db.alone(sql);
    if (!waiting)
      System.out.printf(
          "one query alone takes %.1f ms, this machine has %d cores for the database and the client"
              + " together%n",
          alone, CORES);
    for (int size : SIZES) {
      int parallel = waiting ? size : Math.min(size, CORES);
      System.out.printf(
          "in theory, pool %2d: %d x %.1f ms / %d = %.0f ms%s%n",
          size, REQUESTS, alone, parallel, REQUESTS * alone / parallel, waiting ? "" : " at best");
    }
    var raw =
        rounds((size, round) ->
            new String[] {"burst", "" + size, kind, "" + REQUESTS, waiting || SMALL ? "1" : "2"});
    var p = waiting ? "P1" : "P2";
    raw.forEach((size, rows) -> {
      System.out.printf("%s pool %2d   all done after %s%n", p, size, show(rows, 0, "ms"));
      System.out.printf(
          "%s pool %2d   mean wait for a connection %s%n", p, size, show(rows, 1, "ms"));
      System.out.printf(
          "%s pool %2d   mean time it was held     %s%s%n",
          waiting ? p : "P3", size, show(rows, 2, "ms"), failed(rows, 3));
    });
    compare(p + " all done, pool 5 / 10", raw.get(5), raw.get(10), 0);
    compare(p + " all done, pool 10 / 50", raw.get(10), raw.get(50), 0);
    compare((waiting ? "P1" : "P3") + " held, pool 50 / 10", raw.get(50), raw.get(10), 2);
    raw.forEach((size, rows) ->
        System.out.printf(
            "P4 pool %2d   throughput x held = %s connections%n",
            size,
            rows.stream()
                .map(r -> "%.1f".formatted(REQUESTS / r[0] * r[2]))
                .collect(Collectors.joining(", "))));
  }

  // --- 3: a steady stream

  static void steady() throws Exception {
    double busy = RATE * Db.SLEEP_MS / 1000.0;
    System.out.printf(
        "%n=== 3. a steady stream: %d requests per second at random moments for %d s, the SQL waits"
            + " %d ms, connectionTimeout 1000 ms%n",
        RATE, SECONDS, Db.SLEEP_MS);
    System.out.printf(
        "Little: %d per second x %.3f s = %.1f connections busy on average%n",
        RATE, Db.SLEEP_MS / 1000.0, busy);
    for (int size : SIZES)
      System.out.printf(
          "in theory, pool %2d: %s%n",
          size,
          size <= busy
              ? "can do only %.0f per second, the queue never ends"
                  .formatted(size * 1000.0 / Db.SLEEP_MS)
              : "%.0f%% busy, mean wait up to %.1f ms (Erlang C), about half of it when all queries take the same time"
                  .formatted(100 * busy / size, erlangWait(size, busy, Db.SLEEP_MS)));
    var raw =
        rounds((size, round) ->
            new String[] {"steady", "" + size, "" + RATE, "" + SECONDS, "" + (27 + round)});
    raw.forEach((size, rows) -> {
      var p = size == 5 ? "P6" : "P5";
      System.out.printf(
          "%s pool %2d   arrived %s, timed out %s%n",
          p,
          size,
          list(rows, 0, 0),
          rows.stream()
              .map(r -> "%.0f (%.0f%%)".formatted(r[1], 100 * r[1] / r[0]))
              .collect(Collectors.joining(", ")));
      System.out.printf(
          "%s pool %2d   active  mean %s   max %s%n", p, size, list(rows, 2, 1), list(rows, 3, 0));
      System.out.printf(
          "%s pool %2d   pending mean %s   max %s%n", p, size, list(rows, 4, 1), list(rows, 5, 0));
      System.out.printf(
          "%s pool %2d   wait of those that got one: mean %s   p99 %s   max %s ms%n",
          p, size, list(rows, 6, 1), list(rows, 7, 1), list(rows, 8, 1));
      System.out.printf("%s pool %2d   held    mean %s ms%n", p, size, list(rows, 9, 1));
      System.out.printf(
          "%s pool %2d   metrics: timeout %s   acquire count %s, max %s ms   usage mean %s ms%n",
          p, size, list(rows, 10, 0), list(rows, 11, 0), list(rows, 12, 0), list(rows, 13, 1));
    });
    compare("P5 mean wait, pool 10 / 50", raw.get(10), raw.get(50), 6);
    messages.stream().limit(1).forEach(m -> System.out.println("P6 " + m));
    System.out.printf(
        "this server: max_connections %s, wait_timeout %s s%n",
        Db.value("select @@global.max_connections"), Db.value("select @@global.wait_timeout"));
  }

  /**
   * Mean wait when requests arrive at random and the times they need are exponential; "busy" is
   * Little's number.
   */
  static double erlangWait(int size, double busy, double ms) {
    double term = 1, sum = 0;
    for (int k = 0; k < size; k++) {
      sum += term;
      term *= busy / (k + 1);
    }
    double last = term * size / (size - busy);
    return last / (sum + last) * ms / (size - busy);
  }

  // --- child JVMs

  interface Arguments {
    String[] of(int size, int round);
  }

  static final List<String> messages = new ArrayList<>();

  /** Interleaved rounds, every other one backwards. */
  static Map<Integer, List<double[]>> rounds(Arguments arguments) throws Exception {
    var raw = new LinkedHashMap<Integer, List<double[]>>();
    for (int size : SIZES) raw.put(size, new ArrayList<>());
    for (int round = 0; round < ROUNDS; round++)
      for (int size : round % 2 == 0 ? SIZES : SIZES.reversed())
        for (var line : child("7.1.0", "Child", arguments.of(size, round))) {
          if (line.startsWith("R "))
            raw.get(size)
                .add(
                    java.util.Arrays.stream(line.substring(2).split(" "))
                        .mapToDouble(Double::parseDouble)
                        .toArray());
          if (line.startsWith("M ")) messages.add(line.substring(2));
          if (line.startsWith("M OTHER")) throw new IllegalStateException(line);
        }
    return raw;
  }

  static List<String> child(String version, String main, String... args) throws Exception {
    List<Path> lib;
    try (var files = Files.list(JAR.resolveSibling("lib"))) {
      lib = files.sorted().toList();
    }
    var classpath =
        JAR
            + ":"
            + JAR.resolveSibling("pools/" + version + ".jar")
            + ":"
            + lib.stream().map(Path::toString).collect(Collectors.joining(":"));
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Xmx512m",
                "-Dorg.slf4j.simpleLogger.defaultLogLevel=warn",
                "-cp",
                classpath,
                "lab.pool." + main));
    command.addAll(List.of(args));
    var process = new ProcessBuilder(command).redirectErrorStream(true).start();
    var hook = new Thread(process::destroyForcibly);
    Runtime.getRuntime().addShutdownHook(hook);
    var out = new String(process.getInputStream().readAllBytes()).lines().toList();
    if (process.waitFor() != 0)
      throw new IllegalStateException("child failed\n" + String.join("\n", out));
    Runtime.getRuntime().removeShutdownHook(hook);
    return out;
  }

  // --- numbers

  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    return (s.get((s.size() - 1) / 2) + s.get(s.size() / 2)) / 2;
  }

  static List<Double> column(List<double[]> rows, int i) {
    return rows.stream().map(r -> r[i]).toList();
  }

  static String list(List<double[]> rows, int i, int digits) {
    return column(rows, i).stream()
        .map(d -> ("%." + digits + "f").formatted(d))
        .collect(Collectors.joining("/"));
  }

  static String show(List<double[]> rows, int i, String unit) {
    var v = column(rows, i);
    var s = v.stream().mapToDouble(d -> d).summaryStatistics();
    return "median %.1f %s, range %.1f .. %.1f, raw %s"
        .formatted(median(v), unit, s.getMin(), s.getMax(), list(rows, i, 1));
  }

  static String failed(List<double[]> rows, int i) {
    double sum = column(rows, i).stream().mapToDouble(d -> d).sum();
    return sum == 0 ? "" : ", FAILED REQUESTS " + (int) sum;
  }

  static void compare(String what, List<double[]> x, List<double[]> y, int i) {
    var a = column(x, i).stream().mapToDouble(d -> d).summaryStatistics();
    var b = column(y, i).stream().mapToDouble(d -> d).summaryStatistics();
    boolean overlap = a.getMin() <= b.getMax() && b.getMin() <= a.getMax();
    System.out.printf(
        "%s: %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.1f / %.1f = %.2f times"
                .formatted(
                    median(column(x, i)),
                    median(column(y, i)),
                    median(column(x, i)) / median(column(y, i))));
  }

  static void load(String when) {
    System.out.printf(
        "load average %s: %.2f%n",
        when, ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }
}
