package lab.retry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/// What retries do to a supplier that is in trouble, and what the annotations really do. Timed
/// variants run in a JVM of their own, in interleaved rounds. LAB_SMALL=1 only checks that it
/// works. Measure with:
///
/// ```
/// bin/lock bin/lesson 15-retry
/// ```
public class Retry {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int ROUNDS = SMALL ? 1 : 3;

  static final Map<String, String> NAMES = new LinkedHashMap<>();

  static {
    NAMES.put("none", "P1 no retry");
    NAMES.put("immediate", "P1 maxRetries=3, delay=0");
    NAMES.put("backoff", "P2 + backoff 100, 200, 400 ms");
    NAMES.put("jitter", "P2 + jitter 100 ms");
    NAMES.put("limit", "P3 + 40 requests at a time");
    NAMES.put("breaker", "P8 circuit breaker instead of the limit");
  }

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
    storm();
    burst();
    Semantics.run();
    Orders.run();
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  static void storm() throws Exception {
    section("1 the supplier freezes for " + Child.OUTAGE_MS + " ms");
    int normal = Child.RATE, capacity = Supplier.PER_SECOND, stale = Child.STORM_QUEUE;
    int allowed = capacity * (Supplier.TIMEOUT_MS - Supplier.SERVICE_MS) / 1000;
    System.out.printf(
        "supplier: %d at a time x %d ms = %d requests/s, queue %d, client timeout %d ms; load: %d"
            + " calls/s; good = succeeded within %d ms%n",
        Supplier.SLOTS,
        Supplier.SERVICE_MS,
        capacity,
        stale,
        Supplier.TIMEOUT_MS,
        normal,
        Child.GOOD_MS);
    System.out.printf(
        "in theory: 4 attempts, all failing = 4.0 requests per call = %d/s, more than the %d/s it"
            + " can do%n",
        normal * 4, capacity);
    System.out.printf(
        "in theory: a full queue means waiting %d ms, longer than the client waits, so all its work"
            + " is wasted%n",
        stale * 1000 / capacity);
    System.out.printf(
        "in theory, no retry: the queue must fall from %d to %d at %d/s = %d ms to recover%n",
        stale, allowed, capacity - normal, (stale - allowed) * 1000 / (capacity - normal));
    var variants = List.of("none", "immediate", "backoff", "jitter", "limit", "breaker");
    var raw = rounds("storm", variants);
    for (var v : variants) {
      var rows =
          raw.get(v).stream()
              .filter(l -> l.startsWith("R "))
              .map(l -> l.substring(2).split(" "))
              .toList();
      var name = NAMES.get(v);
      System.out.printf("%s%n", name);
      print(name, "requests per call arriving in the outage", rows, 0);
      print(name, "requests received during the outage", rows, 1);
      System.out.printf(
          "%s   %-42s %s%n",
          name.substring(0, 2),
          "recovered after, ms",
          column(rows, 2).stream()
              .map(ms -> ms < 0 ? "not within " + Child.AFTER_MS : "%.0f".formatted(ms))
              .toList());
      print(name, "most requests in 100 ms", rows, 3);
      print(name, "good calls, whole run, %", rows, 4);
      print(name, "good calls, after the outage, %", rows, 5);
      print(name, "arrived in the outage, ok in the end, %", rows, 6);
      print(name, "p99 of the successful calls, ms", rows, 7);
      System.out.printf(
          "%s   requests per s / good calls, in steps of 500 ms, round 1: %s%n",
          name.substring(0, 2),
          raw.get(v).stream()
              .filter(l -> l.startsWith("T "))
              .findFirst()
              .orElseThrow()
              .substring(2));
    }
    for (var pair :
        new String[][] {
          {"none", "immediate"},
          {"immediate", "backoff"},
          {"backoff", "jitter"},
          {"jitter", "limit"},
          {"jitter", "breaker"}
        }) {
      var x = rowsOf(raw, pair[0]);
      var y = rowsOf(raw, pair[1]);
      var what = NAMES.get(pair[1]).substring(0, 2) + " " + pair[0] + " -> " + pair[1];
      compare(what + ", requests per call in the outage", column(x, 0), column(y, 0));
      compare(what + ", good calls of the whole run", column(x, 4), column(y, 4));
    }
  }

  static void burst() throws Exception {
    section("2 nothing is broken, but " + Child.BURST + " calls arrive at the same moment");
    int room = Supplier.SLOTS + Child.BURST_QUEUE;
    System.out.printf(
        "the queue of the supplier is %d here, so %d fit and %d are refused at once%n",
        Child.BURST_QUEUE, room, Child.BURST - room);
    System.out.printf(
        "in theory: delay=0 wastes all retries at once: (%d + 3 x %d) / %d = %.1f requests per"
            + " call; with a limit nothing is refused: 1.0, and %d ms%n",
        Child.BURST,
        Child.BURST - room,
        Child.BURST,
        (Child.BURST + 3.0 * (Child.BURST - room)) / Child.BURST,
        Child.BURST * 1000 / Supplier.PER_SECOND);
    var variants = List.of("none", "immediate", "backoff", "jitter", "limit");
    var raw = rounds("burst", variants);
    for (var v : variants) {
      var rows = rowsOf(raw, v);
      var name = "P4" + NAMES.get(v).substring(2);
      System.out.println(name);
      print(name, "requests per call", rows, 0);
      print(name, "successful calls of " + Child.BURST, rows, 1);
      print(name, "all done after, ms", rows, 2);
    }
    for (var pair :
        new String[][] {{"immediate", "backoff"}, {"backoff", "jitter"}, {"jitter", "limit"}}) {
      compare(
          "P4 " + pair[0] + " -> " + pair[1] + ", requests per call",
          column(rowsOf(raw, pair[0]), 0),
          column(rowsOf(raw, pair[1]), 0));
      compare(
          "P4 " + pair[0] + " -> " + pair[1] + ", successful calls",
          column(rowsOf(raw, pair[0]), 1),
          column(rowsOf(raw, pair[1]), 1));
    }
  }

  static Map<String, List<String>> rounds(String kind, List<String> variants) throws Exception {
    var raw = new LinkedHashMap<String, List<String>>();
    for (int r = 0; r < ROUNDS; r++)
      for (var v : r % 2 == 0 ? variants : variants.reversed())
        raw.computeIfAbsent(v, _ -> new ArrayList<>()).addAll(child(kind, v));
    return raw;
  }

  static List<String[]> rowsOf(Map<String, List<String>> raw, String v) {
    return raw.get(v).stream()
        .filter(l -> l.startsWith("R "))
        .map(l -> l.substring(2).split(" "))
        .toList();
  }

  // --- numbers

  static List<Double> column(List<String[]> rows, int i) {
    return rows.stream().map(r -> Double.parseDouble(r[i])).toList();
  }

  static void print(String name, String what, List<String[]> rows, int i) {
    var v = column(rows, i);
    System.out.printf(
        "%s   %-42s median %.2f, range %.2f .. %.2f, raw %s%n",
        name.substring(0, 2), what, median(v), min(v), max(v), v);
  }

  static void compare(String what, List<Double> x, List<Double> y) {
    boolean overlap = min(x) <= max(y) && min(y) <= max(x);
    System.out.printf(
        "%s: %s%n",
        what,
        overlap ? "ranges overlap, no difference" : "%.2f -> %.2f".formatted(median(x), median(y)));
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

  /** This is an executable Boot jar, so the child starts the same jar with arguments. */
  static List<String> child(String... args) throws Exception {
    var out = Files.createTempFile("retry", ".txt");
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
      return lines.stream().filter(l -> l.startsWith("R ") || l.startsWith("T ")).toList();
    } finally {
      Files.delete(out);
    }
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
