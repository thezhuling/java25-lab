package lab.pinning;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Every variant runs in a JVM of its own, on JDK 21 or 25, in interleaved rounds. Every raw value
 * is printed. Measure with bin/lock bin/lesson 06-pinning. LAB_SMALL=1 only checks that the program
 * works. Needs the MySQL of bin/up.
 */
public class Pinning {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int CARRIERS = 2;
  static final int THREADS = SMALL ? 10 : 40;
  static final int SLEEP_MS = SMALL ? 50 : 200;
  static final int SHOTS = SMALL ? 1 : 2;
  static final int ROUNDS = SMALL ? 1 : 3;
  static final int BLOCK_MS = SMALL ? 150 : 300;
  static final int BLOCK_ROUNDS = SMALL ? 1 : 2;
  static final int DEFAULT_MAX_POOL = 256;

  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Map<Integer, Path> JDKS = new LinkedHashMap<>();

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    JDKS.put(21, findJdk21());
    JDKS.put(25, Path.of(System.getProperty("java.home")));
    if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");

    section(
        "1 JDK x MySQL driver: "
            + THREADS
            + " virtual threads, SELECT SLEEP("
            + SLEEP_MS / 1000.0
            + "), "
            + CARRIERS
            + " carriers");
    System.out.printf(
        "P1 in theory, carrier kept while waiting: %d / %d = %d batches x %d ms = %d ms%n",
        THREADS, CARRIERS, THREADS / CARRIERS, SLEEP_MS, THREADS / CARRIERS * SLEEP_MS);
    System.out.printf("P1 in theory, carrier given back:         all at once = %d ms%n", SLEEP_MS);
    fourCells();

    section("2 where is the lock: -Djdk.tracePinnedThreads=full, driver 8.0.33, one query");
    for (int jdk : JDKS.keySet()) trace(jdk);

    section(
        "3 A blocks for "
            + BLOCK_MS
            + " ms, B starts 50 ms later, 1 carrier: how long does B have to wait");
    blocking();

    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1

  record Cell(int jdk, String driver) {
    @Override
    public String toString() {
      return "JDK " + jdk + " + driver " + driver;
    }
  }

  static void fourCells() throws Exception {
    var cells =
        List.of(
            new Cell(21, "8.0.33"),
            new Cell(21, "26.10.0"),
            new Cell(25, "8.0.33"),
            new Cell(25, "26.10.0"));
    var ms = new LinkedHashMap<Cell, List<Double>>();
    cells.forEach(c -> ms.put(c, new ArrayList<>()));
    for (int r = 0; r < ROUNDS; r++) {
      for (var c : r % 2 == 0 ? cells : cells.reversed()) {
        for (var line : queries(c, scheduler(CARRIERS, CARRIERS), THREADS, 3, SHOTS)) {
          if (line.startsWith("R ms ")) ms.get(c).add(Double.parseDouble(line.substring(5)));
          else if (r == 0) System.out.println(line.substring(2));
        }
      }
    }
    ms.forEach((c, v) ->
        System.out.printf(
            "P1 %-28s median %6.0f ms   range %5.0f .. %-5.0f raw %s%n",
            c, median(v), min(v), max(v), v));
    compare("P2 driver only, on JDK 21 ", ms, cells.get(0), cells.get(1));
    compare("P2 JDK only, driver 8.0.33", ms, cells.get(0), cells.get(2));
    compare("P2 driver only, on JDK 25 ", ms, cells.get(2), cells.get(3));
    compare("P2 JDK only, driver 26.10.0", ms, cells.get(1), cells.get(3));
  }

  static List<String> queries(Cell c, List<String> options, int threads, int warmUps, int shots)
      throws Exception {
    String classpath =
        JAR + java.io.File.pathSeparator + JAR.resolveSibling("drivers").resolve(c.driver + ".jar");
    return child(c.jdk, options, classpath, "Queries", threads, SLEEP_MS, warmUps, shots);
  }

  static void compare(String what, Map<Cell, List<Double>> ms, Cell a, Cell b) {
    List<Double> x = ms.get(a), y = ms.get(b);
    boolean overlap = min(x) <= max(y) && min(y) <= max(x);
    System.out.printf(
        "%-28s %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.0f / %.0f = %.2f times".formatted(median(x), median(y), median(x) / median(y)));
  }

  static double min(List<Double> v) {
    return v.stream().min(Double::compare).orElseThrow();
  }

  static double max(List<Double> v) {
    return v.stream().max(Double::compare).orElseThrow();
  }

  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    int m = s.size() / 2;
    return s.size() % 2 == 1 ? s.get(m) : (s.get(m - 1) + s.get(m)) / 2;
  }

  // --- 2

  static void trace(int jdk) throws Exception {
    var options = new ArrayList<>(scheduler(CARRIERS, CARRIERS));
    options.add("-Djdk.tracePinnedThreads=full");
    var printed =
        queries(new Cell(jdk, "8.0.33"), options, 1, 0, 1).stream()
            .filter(l -> !l.startsWith("R "))
            .toList();
    System.out.printf(
        "P3 JDK %d: %d lines printed by the JDK%s%n",
        jdk, printed.size(), printed.isEmpty() ? "" : ", frames that hold a monitor:");
    printed.stream()
        .filter(l -> l.contains("<=="))
        .distinct()
        .forEach(l -> System.out.println("P3   " + l.strip()));
  }

  // --- 3

  record Case(String prediction, String name, List<Integer> withDefaultPool) {}

  /** withDefaultPool: on which JDKs to repeat the case with room for 256 carriers. */
  static final List<Case> CASES =
      List.of(
          new Case("P4", "sleep", List.of()),
          new Case("P4", "sleep-in-reentrantlock", List.of()),
          new Case("P4", "sleep-in-synchronized", List.of(21)),
          new Case("P5", "enter-synchronized", List.of(21)),
          new Case("P7", "object-wait", List.of(21)),
          new Case("P8", "class-initializer", List.of(25)),
          new Case("P8", "wait-for-initializer", List.of(25)),
          new Case("P8", "class-loading", List.of(25)),
          new Case("P8", "native-callback", List.of(25)));

  record Run(Case c, int jdk, int maxPool) {}

  static void blocking() throws Exception {
    var runs = new ArrayList<Run>();
    for (var c : CASES) {
      for (int jdk : JDKS.keySet()) runs.add(new Run(c, jdk, 1));
      for (int jdk : c.withDefaultPool) runs.add(new Run(c, jdk, DEFAULT_MAX_POOL));
    }
    runs.removeIf(r ->
        r.jdk == 21 && r.c.name.equals("native-callback")); // the FFM API is final since JDK 22

    var delays = new LinkedHashMap<Run, List<Integer>>();
    var events = new LinkedHashMap<Run, List<String>>();
    for (int r = 0; r < BLOCK_ROUNDS; r++) {
      for (var run : r % 2 == 0 ? runs : runs.reversed()) {
        var options = new ArrayList<>(scheduler(1, run.maxPool));
        if (run.jdk == 25) options.add("--enable-native-access=ALL-UNNAMED");
        events.put(run, new ArrayList<>()); // the last round is enough
        for (var line : child(run.jdk, options, JAR.toString(), "Blocking", run.c.name, BLOCK_MS)) {
          if (line.startsWith("R delay "))
            delays
                .computeIfAbsent(run, _ -> new ArrayList<>())
                .add(Integer.parseInt(line.substring(8)));
          else if (line.startsWith("R event ")) events.get(run).add(line.substring(8));
        }
      }
    }
    for (var run : runs) {
      var d = delays.get(run);
      long late = d.stream().filter(ms -> ms > BLOCK_MS / 2).count();
      System.out.printf(
          "%s %-23s JDK %d maxPoolSize %3d   B waits %-12s %-14s JFR: %s%n",
          run.maxPool == 1
              ? run.c.prediction
              : run.jdk == 25 ? "P9" : run.c.name.equals("object-wait") ? "P7" : "P6",
          run.c.name,
          run.jdk,
          run.maxPool,
          d + " ms",
          late == 0 ? "carrier free" : late == d.size() ? "CARRIER KEPT" : "MIXED",
          events.get(run).isEmpty() ? "no event" : String.join(" | ", events.get(run)));
    }
  }

  // --- child JVMs

  static List<String> scheduler(int parallelism, int maxPool) {
    return List.of(
        "-Djdk.virtualThreadScheduler.parallelism=" + parallelism,
        "-Djdk.virtualThreadScheduler.maxPoolSize=" + maxPool);
  }

  /** Everything the child printed. A child that hangs is killed after a minute. */
  static List<String> child(
      int jdk, List<String> options, String classpath, String main, Object... args)
      throws Exception {
    var out = Files.createTempFile("pinning", ".txt");
    try {
      var command =
          Stream.of(
                  List.of(JDKS.get(jdk).resolve("bin/java").toString()),
                  options,
                  List.of("-cp", classpath, "lab.pinning.child." + main),
                  Stream.of(args).map(String::valueOf).toList())
              .flatMap(List::stream)
              .toList();
      var p =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(out.toFile())
              .start();
      boolean done = p.waitFor(60, TimeUnit.SECONDS);
      if (!done) p.destroyForcibly().waitFor();
      var lines = Files.readAllLines(out);
      if (!done || p.exitValue() != 0)
        throw new IllegalStateException(
            (done ? "exit code " + p.exitValue() : "killed after 60 s")
                + ": JDK "
                + jdk
                + " "
                + main
                + " "
                + List.of(args)
                + "\n"
                + String.join("\n", lines));
      return lines;
    } finally {
      Files.delete(out);
    }
  }

  static Path findJdk21() throws IOException, InterruptedException {
    String home = System.getenv("JAVA21_HOME");
    var macOs = Path.of("/usr/libexec/java_home");
    if (home == null && Files.isExecutable(macOs)) {
      var p =
          new ProcessBuilder(macOs.toString(), "-F", "-v", "21")
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      var found = new String(p.getInputStream().readAllBytes()).strip();
      if (p.waitFor() == 0) home = found;
    }
    if (home == null || !Files.isExecutable(Path.of(home, "bin/java"))) {
      System.err.println(
          "JDK 21 not found"
              + (home == null ? "" : " in " + home)
              + ". Install one, then: export JAVA21_HOME=/path/to/jdk-21");
      System.exit(1);
    }
    return Path.of(home);
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
