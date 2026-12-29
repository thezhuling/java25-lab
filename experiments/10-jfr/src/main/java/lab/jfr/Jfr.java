package lab.jfr;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * Every variant runs in a JVM of its own, the timed ones in interleaved rounds. Every raw value is
 * printed. Measure with bin/lock bin/lesson 10-jfr. LAB_SMALL=1 only checks that the program works.
 */
public class Jfr {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int ROUNDS = SMALL ? 2 : 7;
  static final int CALLS = SMALL ? 20 : 200;
  static final int WARM_UP = SMALL ? 2000 : 60_000;
  static final int REQUESTS = SMALL ? 2000 : 60_000;
  static final int RECORDED = 200_000; // about 3 s, less leaves too few samples

  static final String PKG = "lab.jfr.child.";
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path JDK25 = Path.of(System.getProperty("java.home"));
  static Path dir;

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
    dir = Files.createTempDirectory("jfr-lesson").toRealPath();
    try {
      section("1 method timing against our own nanoTime books");
      timing();
      section("2 what a filter can say");
      filters();
      section("3 switch it on in a running JVM");
      attach();
      section("4 method trace: every call, with its caller");
      trace();
      section("5 find the hot spot, fix it, record again");
      hotSpot();
      confirm();
      cpuTime();
      section("6 waiting is not sampled");
      waiting();
      section("7 the same program recorded by JDK 11");
      jdk11();
      section(
          "8 cost of a recording: "
              + ROUNDS
              + " interleaved rounds, "
              + REQUESTS
              + " requests, one JVM per value");
      recordingCost();
      section("9 cost per call on a method of a few ns: " + ROUNDS + " interleaved rounds");
      tinyCost();
    } finally {
      try (var files = Files.walk(dir)) {
        for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
      }
    }
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1

  static void timing() throws Exception {
    var file = dir.resolve("timing.jfr");
    var books = new LinkedHashMap<String, long[]>();
    for (var line :
        results(
            child(JDK25, List.of(record(file, "method-timing=" + PKG + "Shop")), "Calls", CALLS))) {
      var p = line.split(" ");
      books.put(
          p[0], new long[] {Long.parseLong(p[1]), Long.parseLong(p[2]), Long.parseLong(p[3])});
    }
    var jfr = new LinkedHashMap<String, RecordedEvent>();
    for (var e : RecordingFile.readAllEvents(file))
      if (e.getEventType().getName().equals("jdk.MethodTiming"))
        jfr.put(e.getValue("method.name"), e);
    books.forEach((name, b) -> {
      var e = jfr.get(name);
      double avg = e.getDuration("average").toNanos(), max = e.getDuration("maximum").toNanos();
      System.out.printf(
          "%s %-8s calls: ours %d, JFR %d   avg ms: ours %.3f, JFR %.3f (%+.2f%%)   max ms: ours"
              + " %.3f, JFR %.3f   min ms: JFR %.3f%n",
          name.equals("growing") ? "P2" : "P1",
          name,
          b[0],
          e.getLong("invocations"),
          b[1] / 1e6,
          avg / 1e6,
          (avg / b[1] - 1) * 100,
          b[2] / 1e6,
          max / 1e6,
          e.getDuration("minimum").toNanos() / 1e6);
    });
    System.out.println(
        "P1 one in four calls of reserve throws; growing was called twice, 10 ms and then 20 ms");
    show("P1", jfr("view", "--width", "110", "method-timing", file.toString()));
  }

  // --- 2

  static void filters() throws Exception {
    filter("P2", "class", "Shop");
    filter("P2", "class::method", "Shop::search");
    filter("P2", "::method", "::search");
    filter("P2", "@annotation", "@Timed");
    filter("P2", "two targets", "Shop::price;Audit::write");
    filter("P2", "interface method", "Quoter::search");
    filter("P3", "misspelled method", "Shop::serach");
    filter("P3", "dot instead of ::", "Shop.search");
    filter("P3", "wildcard", "Shop::*");
  }

  static void filter(String prediction, String what, String filter) throws Exception {
    var full =
        Stream.of(filter.split(";"))
            .map(f ->
                f.startsWith("::") ? f : f.startsWith("@") ? "@" + PKG + f.substring(1) : PKG + f)
            .collect(Collectors.joining(";"));
    var file = dir.resolve("filter-" + System.nanoTime() + ".jfr");
    var r = run(JDK25, List.of(record(file, "method-timing=" + full)), "Calls", 3);
    var rows =
        Files.exists(file)
            ? RecordingFile.readAllEvents(file).stream()
                .filter(e -> e.getEventType().getName().equals("jdk.MethodTiming"))
                .map(e -> {
                  var m = e.getValue("method");
                  return shortName(((jdk.jfr.consumer.RecordedMethod) m))
                      + " x"
                      + e.getLong("invocations");
                })
                .sorted()
                .toList()
            : List.of();
    System.out.printf(
        "%s %-18s %-26s exit %d, rows: %s%n",
        prediction, what, filter, r.exit, rows.isEmpty() ? "none" : rows);
    r.lines.stream()
        .filter(l ->
            !l.startsWith("R ")
                && !l.contains("Started recording")
                && !l.contains("Use jcmd")
                && !l.endsWith("[jfr,startup] "))
        .limit(4)
        .forEach(l -> System.out.println(prediction + "   JVM says: " + l));
  }

  static String shortName(jdk.jfr.consumer.RecordedMethod m) {
    return m.getType().getName().replace(PKG, "") + "." + m.getName();
  }

  // --- 3

  static void attach() throws Exception {
    var p =
        new ProcessBuilder(
                JDK25.resolve("bin/java").toString(), "-cp", JAR.toString(), PKG + "Calls", "serve")
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    try (var in = p.inputReader();
        var out = p.outputWriter()) {
      in.readLine();
      Thread.sleep(1000);
      String pid = String.valueOf(p.pid());
      var file = dir.resolve("live.jfr").toString();
      long before = ask(out, in);
      show(
          "P4",
          tool("jcmd", pid, "JFR.start", "name=live", "method-timing=" + PKG + "Shop::search"));
      Thread.sleep(2000);
      show("P4 while recording:", tool("jcmd", pid, "JFR.view", "method-timing"));
      show("P4", tool("jcmd", pid, "JFR.dump", "name=live", "filename=" + file));
      show("P4", tool("jcmd", pid, "JFR.stop", "name=live"));
      long after = ask(out, in);
      long counted =
          RecordingFile.readAllEvents(Path.of(file)).stream()
              .filter(e -> e.getEventType().getName().equals("jdk.MethodTiming"))
              .mapToLong(e -> e.getLong("invocations"))
              .max()
              .orElse(-1);
      System.out.printf(
          "P4 our own count: %d before JFR.start, %d after JFR.stop, difference %d; JFR counted %d"
              + " up to the dump%n",
          before, after, after - before, counted);
      // MethodTiming is written once per chunk. With a period of its own it can be watched live.
      show(
          "P4",
          tool(
              "jcmd",
              pid,
              "JFR.start",
              "name=often",
              "method-timing=" + PKG + "Shop::search",
              "jdk.MethodTiming#period=1s"));
      for (int i = 0; i < 2; i++) {
        Thread.sleep(2500);
        show("P4 period=1s:", tool("jcmd", pid, "JFR.view", "method-timing"));
      }
      show(
          "P4 biggest events:",
          jfr("summary", file).stream()
              .filter(l -> l.matches("\\s*jdk\\.\\S+\\s+[1-9].*"))
              .limit(6)
              .toList());
    } finally {
      p.destroy();
      p.waitFor();
    }
  }

  static long ask(java.io.Writer out, java.io.BufferedReader in) throws IOException {
    out.write("\n");
    out.flush();
    return Long.parseLong(in.readLine().substring(2));
  }

  // --- 4

  static void trace() throws Exception {
    for (String threshold : List.of("0ms", "3ms")) {
      var file = dir.resolve("trace-" + threshold + ".jfr");
      child(
          JDK25,
          List.of(
              record(
                  file, "method-trace=" + PKG + "Shop", "jdk.MethodTrace#threshold=" + threshold)),
          "Calls",
          5);
      var names =
          RecordingFile.readAllEvents(file).stream()
              .filter(e -> e.getEventType().getName().equals("jdk.MethodTrace"))
              .collect(
                  Collectors.groupingBy(
                      e -> e.<String>getValue("method.name"), TreeMap::new, Collectors.counting()));
      System.out.println("trace threshold " + threshold + ", events per method: " + names);
      if (threshold.equals("3ms")) {
        show("trace", jfr("view", "--width", "110", "method-calls", file.toString()));
        show(
            "trace",
            jfr("print", "--events", "MethodTrace", "--stack-depth", "3", file.toString()).stream()
                .limit(12)
                .toList());
      }
    }
  }

  // --- 5

  static void hotSpot() throws Exception {
    for (String variant : List.of("slow", "fixed")) {
      var file = dir.resolve(variant + ".jfr");
      var lines = child(JDK25, HEAP, "Pricing", variant, 60_000, RECORDED, "default", file);
      var r = results(lines).getFirst().split(" ");
      double ms = Double.parseDouble(r[0]);
      System.out.printf(
          "%n%s: %d requests in %.0f ms, %s bytes allocated per request%n",
          variant, RECORDED, ms, r[1]);
      lines.stream()
          .filter(l -> l.startsWith("W "))
          .forEach(l ->
              System.out.println("warm-up, us per request, tenth by tenth: " + l.substring(2)));
      var samples = samples(file);
      System.out.printf(
          "P5 %s: %d samples of the main thread, at most %.0f ms / 20 ms = %.0f expected%n",
          variant, samples.size(), ms, ms / 20);
      show("P5", head(jfr("view", "--width", "100", "hot-methods", file.toString()), 9));
      shares("P5 " + variant + ", samples by first frame of our own", samples, _ -> 1L);
      show("P6", head(jfr("view", "--width", "100", "allocation-by-site", file.toString()), 9));
      // The weight of an event is what its thread allocated since its previous event. For the first
      // event that is everything since
      // the thread started, here the whole warm-up, and the built-in view counts it in.
      var allocations = allocations(file);
      var first = allocations.removeFirst();
      double gb = allocations.stream().mapToLong(e -> e.getLong("weight")).sum() / 1e9;
      System.out.printf(
          "P6 first event of the thread: %.2f GB, in %s; the warm-up allocated about %.2f GB%n",
          first.getLong("weight") / 1e9, ownFrame(first), Double.parseDouble(r[1]) * 60_000 / 1e9);
      System.out.printf(
          "P6 all others: %.2f GB, the thread itself reports %.2f GB%n",
          gb, Double.parseDouble(r[1]) * RECORDED / 1e9);
      shares(
          "P6 " + variant + ", allocated bytes by first frame of our own, without that first event",
          allocations,
          e -> e.getLong("weight"));
    }
  }

  /** Sampling named a suspect. Method timing says how often it runs, also inside the JDK. */
  static void confirm() throws Exception {
    for (String variant : List.of("slow", "fixed")) {
      var file = dir.resolve("confirm-" + variant + ".jfr");
      child(
          JDK25,
          List.of(
              record(
                  file,
                  "method-timing="
                      + PKG
                      + "Pricing::validFlightNo;java.util.regex.Pattern::compile")),
          "Pricing",
          variant,
          0,
          100);
      System.out.printf("%nP5 %s, 100 requests of 40 offers:%n", variant);
      show("P5", jfr("view", "--width", "110", "method-timing", file.toString()));
    }
  }

  /** The experimental sampler needs a Linux kernel timer. */
  static void cpuTime() throws Exception {
    var file = dir.resolve("cpu.jfr");
    var lines =
        child(
            JDK25,
            List.of(record(file, "jdk.CPUTimeSample#enabled=true")),
            "Pricing",
            "slow",
            WARM_UP,
            REQUESTS);
    System.out.printf(
        "%n%s: jdk.CPUTimeSample enabled, %d events, jdk.ExecutionSample %d events%n",
        System.getProperty("os.name"),
        events(file, "jdk.CPUTimeSample").size(),
        events(file, "jdk.ExecutionSample").size());
    lines.stream().filter(l -> l.contains("warning")).limit(3).forEach(System.out::println);
  }

  static List<RecordedEvent> samples(Path file) throws IOException {
    return events(file, "jdk.ExecutionSample").stream()
        .filter(e ->
            e.getThread("sampledThread") != null
                && "main".equals(e.getThread("sampledThread").getJavaName()))
        .toList();
  }

  static List<RecordedEvent> allocations(Path file) throws IOException {
    return events(file, "jdk.ObjectAllocationSample").stream()
        .filter(e -> "main".equals(e.getThread().getJavaName()))
        .sorted(Comparator.comparing(RecordedEvent::getStartTime))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  static List<RecordedEvent> events(Path file, String type) throws IOException {
    return RecordingFile.readAllEvents(file).stream()
        .filter(e -> e.getEventType().getName().equals(type))
        .toList();
  }

  /**
   * The built-in views group by the top frame. This walks down to the first method that is ours.
   */
  static void shares(
      String title, List<RecordedEvent> events, Function<RecordedEvent, Long> weight) {
    var sums = new TreeMap<String, Long>();
    long biggest = events.stream().mapToLong(weight::apply).max().orElse(0);
    for (var e : events) sums.merge(ownFrame(e), weight.apply(e), Long::sum);
    long total = Math.max(1, sums.values().stream().mapToLong(Long::longValue).sum());
    System.out.printf(
        "%s (%d events, the biggest one weighs %.1f%%):%n",
        title, events.size(), 100.0 * biggest / total);
    sums.entrySet().stream()
        .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
        .limit(5)
        .forEach(e ->
            System.out.printf(
                "   %5.1f%%  %-40s %d%n", 100.0 * e.getValue() / total, e.getKey(), e.getValue()));
  }

  static String ownFrame(RecordedEvent e) {
    if (e.getStackTrace() == null) return "(no stack)";
    return e.getStackTrace().getFrames().stream()
        .filter(RecordedFrame::isJavaFrame)
        .map(RecordedFrame::getMethod)
        .filter(m -> m.getType().getName().startsWith("lab."))
        .findFirst()
        .map(Jfr::shortName)
        .orElse("(none of ours)");
  }

  // --- 6

  static void waiting() throws Exception {
    for (String extra : List.of("", "jdk.ThreadSleep#threshold=0ms")) {
      var file = dir.resolve("waiting" + extra.length() + ".jfr");
      var settings = new ArrayList<>(List.of("method-timing=" + PKG + "Waiting"));
      if (!extra.isEmpty()) settings.add(extra);
      child(
          JDK25, List.of(record(file, settings.toArray(String[]::new))), "Waiting", SMALL ? 4 : 20);
      var sleeps =
          events(file, "jdk.ThreadSleep").stream()
              .filter(e -> "main".equals(e.getThread().getJavaName()))
              .collect(
                  Collectors.groupingBy(
                      e -> e.getDuration().toMillis() < 30 ? "short (5 ms)" : "long (60 ms)",
                      TreeMap::new,
                      Collectors.counting()));
      System.out.printf(
          "P9 %s: jdk.ThreadSleep events of the main thread %s%n",
          extra.isEmpty() ? "default settings" : extra, sleeps);
      if (!extra.isEmpty()) continue;
      shares("P9 samples by first frame of our own", samples(file), _ -> 1L);
      show("P9", jfr("view", "--width", "110", "method-timing", file.toString()));
      show("P9", jfr("view", "--width", "110", "latencies-by-type", file.toString()));
      show(
          "P9 our own event:",
          jfr("print", "--events", "lab.SupplierCall", file.toString()).stream().limit(8).toList());
    }
  }

  // --- 7

  static void jdk11() throws Exception {
    var jdk11 = findJdk(11);
    if (jdk11 == null) {
      System.out.println("JDK 11 not found, skipped. Set JAVA11_HOME to run this part.");
      return;
    }
    var file = dir.resolve("jdk11.jfr");
    // profile: on JDK 11 the allocation events are off in default.jfc
    child(jdk11, HEAP, "Pricing", "slow", 60_000, RECORDED, "profile", file);
    shares("JDK 11, samples by first frame of our own", samples(file), _ -> 1L);
    shares(
        "JDK 11, TLAB bytes by first frame of our own",
        events(file, "jdk.ObjectAllocationInNewTLAB"),
        e -> e.getLong("tlabSize"));
    show(
        "jfr of JDK 25 on the JDK 11 file:",
        head(jfr("view", "--width", "100", "hot-methods", file.toString()), 7));
    show(
        "jfr of JDK 25 on the JDK 11 file:",
        head(jfr("view", "--width", "100", "allocation-by-site", file.toString()), 7));
    show(
        "jfr of JDK 11:",
        exec(List.of(jdk11.resolve("bin/jfr").toString(), "view", "hot-methods", file.toString()))
            .lines
            .stream()
            .filter(l -> !l.isBlank())
            .limit(2)
            .toList());
    var own = dir.resolve("jdk11-event.jfr");
    child(jdk11, List.of("-XX:StartFlightRecording=filename=" + own), "Waiting", 1);
    show("our own event on JDK 11:", jfr("print", "--events", "lab.SupplierCall", own.toString()));
    var r =
        run(
            jdk11,
            List.of(
                "-XX:StartFlightRecording=filename="
                    + dir.resolve("no.jfr")
                    + ",method-timing="
                    + PKG
                    + "Shop"),
            "Calls",
            1);
    System.out.println(
        "JDK 11 with method-timing: exit "
            + r.exit
            + ", "
            + r.lines.stream().filter(l -> !l.startsWith("R ")).limit(3).toList());
  }

  // --- 8 and 9

  static final List<String> HEAP = List.of("-Xms512m", "-Xmx512m");

  static void recordingCost() throws Exception {
    var variants = new LinkedHashMap<String, Variant>();
    variants.put("slow, no recording", () -> pricing("slow", null));
    variants.put("slow, default.jfc", () -> pricing("slow", "default"));
    variants.put("slow, profile.jfc", () -> pricing("slow", "profile"));
    variants.put("fixed, no recording", () -> pricing("fixed", null));
    var ms = rounds(variants, "ms", "P7");
    compare(
        "P7 default.jfc against no recording", ms, "slow, no recording", "slow, default.jfc", "ms");
    compare(
        "P7 profile.jfc against no recording", ms, "slow, no recording", "slow, profile.jfc", "ms");
    compare("P6 only the regex changed", ms, "slow, no recording", "fixed, no recording", "ms");
  }

  static double pricing(String variant, String settings) throws Exception {
    var options = new ArrayList<>(HEAP);
    if (settings != null)
      options.add(
          "-XX:StartFlightRecording:settings=" + settings + ",filename=" + dir.resolve("cost.jfr"));
    return Double.parseDouble(
        results(child(JDK25, options, "Pricing", variant, WARM_UP, REQUESTS))
            .getFirst()
            .split(" ")[0]);
  }

  static void tinyCost() throws Exception {
    System.out.printf("P8 smallest step of the clock on this machine: %d ns%n", clockStep());
    // the same recording in all three, only the filter differs
    var variants = new LinkedHashMap<String, Variant>();
    variants.put("recording, no filter", () -> tiny(200_000_000, null));
    variants.put("method-timing", () -> tiny(10_000_000, "method-timing=" + PKG + "Tiny::mix"));
    variants.put("method-trace", () -> tiny(500_000, "method-trace=" + PKG + "Tiny::mix"));
    var ns = rounds(variants, "ns per call", "P8");
    double base = median(ns.get("recording, no filter"));
    for (String v : List.of("method-timing", "method-trace")) {
      compare("P8 " + v, ns, "recording, no filter", v, "ns");
      System.out.printf("P8 %s adds %.1f ns per call%n", v, median(ns.get(v)) - base);
    }
    var file = dir.resolve("cost.jfr");
    tiny(10_000_000, "method-timing=" + PKG + "Tiny::mix");
    show(
        "P8 what JFR itself reports:",
        jfr("view", "--width", "110", "method-timing", file.toString()));
    tiny(500_000, "method-trace=" + PKG + "Tiny::mix");
    System.out.printf(
        "P8 method-trace: %d calls, %d events in the file, %.0f MB%n",
        SMALL ? 60_000 : 600_000, events(file, "jdk.MethodTrace").size(), Files.size(file) / 1e6);
  }

  static double tiny(int calls, String setting) throws Exception {
    int n = SMALL ? calls / 10 : calls;
    var o =
        record(dir.resolve("cost.jfr"), setting == null ? new String[0] : new String[] {setting});
    return Double.parseDouble(
        results(child(JDK25, List.of(o), "Tiny", n / 5, n)).getFirst().split(" ")[0]);
  }

  static long clockStep() {
    long step = Long.MAX_VALUE;
    for (int i = 0; i < 1_000_000; i++) {
      long a = System.nanoTime(), d = System.nanoTime() - a;
      if (d > 0) step = Math.min(step, d);
    }
    return step;
  }

  interface Variant {
    double run() throws Exception;
  }

  static Map<String, List<Double>> rounds(
      Map<String, Variant> variants, String unit, String prediction) throws Exception {
    var values = new LinkedHashMap<String, List<Double>>();
    variants.keySet().forEach(v -> values.put(v, new ArrayList<>()));
    var names = List.copyOf(variants.keySet());
    for (int r = 0; r < ROUNDS; r++)
      for (var v : r % 2 == 0 ? names : names.reversed()) values.get(v).add(variants.get(v).run());
    values.forEach((v, x) ->
        System.out.printf(
            "%s %-21s median %8.1f %s   range %.1f .. %.1f   raw %s%n",
            prediction,
            v,
            median(x),
            unit,
            min(x),
            max(x),
            x.stream().map("%.1f"::formatted).toList()));
    return values;
  }

  static void compare(
      String what, Map<String, List<Double>> values, String a, String b, String unit) {
    List<Double> x = values.get(a), y = values.get(b);
    boolean overlap = min(x) <= max(y) && min(y) <= max(x);
    System.out.printf(
        "%s: %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.1f -> %.1f %s, %+.1f%%"
                .formatted(median(x), median(y), unit, (median(y) / median(x) - 1) * 100));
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

  // --- processes

  record Result(int exit, List<String> lines) {}

  static String record(Path file, String... settings) {
    return "-XX:StartFlightRecording:"
        + Stream.concat(Stream.of("filename=" + file), Stream.of(settings))
            .collect(Collectors.joining(","));
  }

  static List<String> child(Path jdk, List<String> options, String main, Object... args)
      throws Exception {
    var r = run(jdk, options, main, args);
    if (r.exit != 0)
      throw new IllegalStateException(
          main + " " + options + " ended with " + r.exit + "\n" + String.join("\n", r.lines));
    return r.lines;
  }

  static Result run(Path jdk, List<String> options, String main, Object... args) throws Exception {
    return exec(
        Stream.of(
                List.of(jdk.resolve("bin/java").toString()),
                options,
                List.of("-cp", JAR.toString(), PKG + main),
                Stream.of(args).map(String::valueOf).toList())
            .flatMap(List::stream)
            .toList());
  }

  static List<String> results(List<String> lines) {
    return lines.stream().filter(l -> l.startsWith("R ")).map(l -> l.substring(2)).toList();
  }

  static List<String> jfr(String... args) throws Exception {
    return tool("jfr", args);
  }

  /** Prints the command as well, so that it can be repeated by hand. */
  static List<String> tool(String name, String... args) throws Exception {
    System.out.println("$ " + name + " " + String.join(" ", args).replace(dir + "/", ""));
    return exec(Stream.concat(Stream.of(JDK25.resolve("bin/" + name).toString()), Stream.of(args))
            .toList())
        .lines;
  }

  static Result exec(List<String> command) throws Exception {
    var out = Files.createTempFile(dir, "out", ".txt");
    var p =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
    if (!p.waitFor(60, TimeUnit.SECONDS)) {
      p.destroyForcibly().waitFor();
      throw new IllegalStateException("killed after 60 s: " + command);
    }
    return new Result(p.exitValue(), Files.readAllLines(out));
  }

  static void show(String label, List<String> lines) {
    lines.stream()
        .filter(l -> !l.isBlank())
        .forEach(l -> System.out.println(label + " | " + l.replace(dir + "/", "")));
  }

  static List<String> head(List<String> lines, int n) {
    return lines.stream().filter(l -> !l.isBlank()).limit(n).toList();
  }

  static Path findJdk(int version) throws IOException, InterruptedException {
    String home = System.getenv("JAVA" + version + "_HOME");
    var macOs = Path.of("/usr/libexec/java_home");
    if (home == null && Files.isExecutable(macOs)) {
      var p =
          new ProcessBuilder(macOs.toString(), "-F", "-v", String.valueOf(version))
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      var found = new String(p.getInputStream().readAllBytes()).strip();
      if (p.waitFor() == 0) home = found;
    }
    return home != null && Files.isExecutable(Path.of(home, "bin/java")) ? Path.of(home) : null;
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
