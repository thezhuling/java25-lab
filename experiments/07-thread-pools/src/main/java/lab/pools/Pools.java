package lab.pools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * What is a thread pool still good for? Timed variants run in a JVM of their own, in interleaved
 * rounds. Measure with bin/lock bin/lesson 07-thread-pools. LAB_SMALL=1 only checks that the
 * program works.
 */
public class Pools {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int ROUNDS = SMALL ? 1 : 3;
  static final int SHOTS = SMALL ? 1 : 2;
  static final int CORES = Runtime.getRuntime().availableProcessors();

  record Variant(String prediction, String name, String kind, String... properties) {}

  static final String ON = "spring.threads.virtual.enabled=true",
      OFF = "spring.threads.virtual.enabled=false";
  static final String SIMPLE = "spring.task.execution.simple.concurrency-limit=40";

  static final Variant FIXED = new Variant("P1", "threads reused,  limit 40: fixed pool", "fixed"),
      SEMAPHORE =
          new Variant("P1", "threads thrown away, limit 40: virtual + semaphore", "semaphore"),
      CACHED = new Variant("P1", "threads reused,  no limit: cached pool", "cached"),
      VIRTUAL = new Variant("P1", "threads thrown away, no limit: virtual", "virtual"),
      ASYNC_OFF = new Variant("P2", "@Async, switch off", "plain", OFF),
      ASYNC_ON = new Variant("P2", "@Async, switch on", "plain", ON),
      ON_POOL =
          new Variant(
              "P2",
              "@Async, switch on,  pool.max-size=40",
              "plain",
              ON,
              "spring.task.execution.pool.max-size=40"),
      OFF_SIMPLE =
          new Variant(
              "P2", "@Async, switch off, simple.concurrency-limit=40", "plain", OFF, SIMPLE),
      ON_SIMPLE =
          new Variant("P3", "@Async, switch on,  simple.concurrency-limit=40", "plain", ON, SIMPLE),
      ON_ANNOTATION = new Variant("P3", "@Async, switch on,  @ConcurrencyLimit(40)", "limited", ON),
      OWN_OFF = new Variant("P4", "@Async, own pool of 40, switch off", "own", OFF),
      OWN_ON = new Variant("P4", "@Async, own pool of 40, switch on", "own", ON);

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      Child.run(args);
      return;
    }
    if (System.getenv("LAB_CHECK") != null) {
      ModernCheck.run(Path.of(System.getenv("LAB_CHECK")));
      return;
    }
    long t0 = System.nanoTime();
    if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
    System.out.printf(
        "downstream: %d at a time, %d may queue, %d ms each; one batch is %d calls%n",
        Downstream.SLOTS, Downstream.QUEUE, Downstream.SERVICE_MS, Child.CALLS);
    theory("limit 40", 40);
    theory("default pool, 8 threads", 8);

    section("1 the limit and the reuse of threads are two things");
    var plain = batches(ROUNDS, SHOTS, FIXED, SEMAPHORE, CACHED, VIRTUAL);
    compare("P1 fixed pool / virtual + semaphore", plain.get(FIXED), plain.get(SEMAPHORE));

    section("2 the same @Async method, no executor of our own");
    var async = batches(ROUNDS, SHOTS, ASYNC_OFF, ASYNC_ON, ON_SIMPLE, ON_ANNOTATION);
    compare(
        "P3 simple.concurrency-limit / @ConcurrencyLimit",
        async.get(ON_SIMPLE),
        async.get(ON_ANNOTATION));
    System.out.println("settings of the other mode, one shot each:");
    batches(1, 1, ON_POOL, OFF_SIMPLE);

    section("3 the same @Async method, an own ThreadPoolTaskExecutor");
    var own = batches(ROUNDS, SHOTS, OWN_OFF, OWN_ON);
    compare("P4 switch off / on", own.get(OWN_OFF), own.get(OWN_ON));

    section("4 which executor runs @Async when no name is given");
    WhichExecutor.run();

    section("5 four ways to limit");
    Limits.run();

    section(
        "6 computing: "
            + 2 * CORES
            + " tasks on "
            + CORES
            + " cores, and one tiny virtual thread that comes later");
    computing();

    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  static void theory(String what, int limit) {
    System.out.printf(
        "in theory, %-24s %d / %d = %d rounds x %d ms = %d ms%n",
        what + ":",
        Child.CALLS,
        limit,
        Math.ceilDiv(Child.CALLS, limit),
        Downstream.SERVICE_MS,
        Math.ceilDiv(Child.CALLS, limit) * Downstream.SERVICE_MS);
  }

  /** Raw lines "elapsed submit max threads ok refused virtual" of every variant. */
  static Map<Variant, List<Double>> batches(int rounds, int shots, Variant... variants)
      throws Exception {
    var raw = new LinkedHashMap<Variant, List<String[]>>();
    for (var v : variants) raw.put(v, new ArrayList<>());
    for (int r = 0; r < rounds; r++) {
      for (var v : r % 2 == 0 ? List.of(variants) : List.of(variants).reversed()) {
        var args =
            Stream.concat(
                    Stream.of("batch", v.kind, String.valueOf(shots)), Stream.of(v.properties))
                .toArray(String[]::new);
        for (var line : child(args)) raw.get(v).add(line.split(" "));
      }
    }
    var elapsed = new LinkedHashMap<Variant, List<Double>>();
    raw.forEach((v, rows) -> {
      elapsed.put(v, column(rows, 0));
      System.out.printf(
          "%s %-50s max concurrency %-9s threads %-9s ok %-9s refused %-9s %s%n",
          v.prediction,
          v.name,
          range(rows, 2),
          range(rows, 3),
          range(rows, 4),
          range(rows, 5),
          rows.getFirst()[6].equals("true") ? "virtual" : "platform");
      System.out.printf("%s   all done after %s%n", v.prediction, show(elapsed.get(v)));
      System.out.printf("%s   submitting took %s%n", v.prediction, show(column(rows, 1)));
    });
    return elapsed;
  }

  static void computing() throws Exception {
    var kinds = List.of("virtual", "fixed");
    var total = new LinkedHashMap<String, List<Double>>();
    var tiny = new LinkedHashMap<String, List<Double>>();
    var single = new ArrayList<Double>();
    for (int r = 0; r < ROUNDS; r++)
      for (var kind : r % 2 == 0 ? kinds : kinds.reversed())
        for (var line : child("compute", kind, String.valueOf(SHOTS))) {
          var f = line.split(" ");
          total.computeIfAbsent(kind, _ -> new ArrayList<>()).add(Double.parseDouble(f[0]));
          tiny.computeIfAbsent(kind, _ -> new ArrayList<>()).add(Double.parseDouble(f[1]));
          single.add(Double.parseDouble(f[2]));
        }
    System.out.printf("   one task alone %s%n", show(single));
    for (var kind : kinds) {
      var name =
          kind.equals("virtual")
              ? "computing in virtual threads"
              : "computing in a pool of " + CORES + " platform threads";
      System.out.printf("P9 %-45s all done after %s%n", name, show(total.get(kind)));
      System.out.printf("P9 %-45s the tiny one waits %s%n", name, show(tiny.get(kind)));
    }
    compare("P9 all done, virtual / pool", total.get("virtual"), total.get("fixed"));
    compare("P9 tiny one waits, virtual / pool", tiny.get("virtual"), tiny.get("fixed"));
  }

  // --- numbers

  static List<Double> column(List<String[]> rows, int i) {
    return rows.stream().map(r -> Double.parseDouble(r[i])).toList();
  }

  static String range(List<String[]> rows, int i) {
    var s = rows.stream().mapToInt(r -> Integer.parseInt(r[i])).summaryStatistics();
    return s.getMin() == s.getMax() ? "" + s.getMin() : s.getMin() + ".." + s.getMax();
  }

  static String show(List<Double> v) {
    return "median %.1f ms, range %.1f .. %.1f, raw %s".formatted(median(v), min(v), max(v), v);
  }

  static void compare(String what, List<Double> x, List<Double> y) {
    boolean overlap = min(x) <= max(y) && min(y) <= max(x);
    System.out.printf(
        "%s: %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.1f / %.1f = %.2f times".formatted(median(x), median(y), median(x) / median(y)));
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

  // --- child JVMs

  /**
   * This is an executable Boot jar, so the child starts the same jar with arguments. Returns the
   * lines after "R ".
   */
  static List<String> child(String... args) throws Exception {
    var out = Files.createTempFile("pools", ".txt");
    try {
      var command =
          Stream.concat(
                  Stream.of(
                      Path.of(System.getProperty("java.home"), "bin/java").toString(),
                      "-jar",
                      Path.of(System.getProperty("java.class.path")).toAbsolutePath().toString()),
                  Stream.of(args))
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
        throw new IllegalStateException(String.join(" ", args) + "\n" + String.join("\n", lines));
      return lines.stream().filter(l -> l.startsWith("R ")).map(l -> l.substring(2)).toList();
    } finally {
      Files.delete(out);
    }
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
