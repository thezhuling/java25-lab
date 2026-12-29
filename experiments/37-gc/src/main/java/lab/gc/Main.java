package lab.gc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import jdk.jfr.consumer.RecordingFile;

/// Five garbage collectors under the same load. Every variant runs in a JVM of its own, one at a
/// time, in interleaved rounds, and every raw value is printed.
///
/// ```
/// bin/lock bin/lesson 37-gc                                    # measure, about 10 minutes
/// LAB_SMALL=1 bin/lesson 37-gc                                 # only checks that it works
/// LAB_PART=12 bin/lesson 37-gc                                 # some of the four parts
/// LAB_LOGS=runs/gc-logs bin/lesson 37-gc                       # keep the GC logs
/// LAB_CHECK=modern/target/modern.jar bin/lesson 37-gc          # check the exercise instead
/// ```
public class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final String PARTS = System.getenv().getOrDefault("LAB_PART", "1234");

  static final int HEAP = SMALL ? 320 : 1024;
  static final int ENTRIES = SMALL ? 100_000 : 380_000;
  static final int RATE = SMALL ? 1000 : 3000;
  static final int UPDATES = 16;
  static final int COPIES = 26;
  static final int ROUNDS = SMALL ? 1 : 3;
  static final double WARM = SMALL ? 1 : 5, MEASURE = SMALL ? 3 : 18, CLOSED = SMALL ? 1 : 3;
  static final int TIGHT_ROUNDS = SMALL ? 1 : 2;
  static final double TIGHT_WARM = SMALL ? 1 : 3, TIGHT_MEASURE = SMALL ? 2 : 5;

  record Variant(String name, Path jdk, String... flags) {}

  static final Path JDK25 = Path.of(System.getProperty("java.home"));
  static Path jdk11, dir;
  static List<Variant> variants;
  static Variant g1;

  /** Everything seen in one run. Died is null when it reached the end. */
  record Run(
      Variant variant,
      String died,
      Map<String, String> r,
      GcLog window,
      long rss,
      double footprint,
      long live,
      long perSecond,
      String closedDied,
      long[] nmt,
      GcLog closed,
      double pacing,
      long swapouts,
      long swapins) {
    double num(String key) {
      return Double.parseDouble(r.get(key));
    }

    double ms(String key) {
      return num(key) / 1e6;
    }

    double seconds() {
      return (num("to") - num("from")) / 1000;
    }
  }

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    if (check != null) {
      ModernCheck.run(Path.of(check));
      return;
    }
    long t0 = System.nanoTime();
    if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
    jdk11 = java11Home();
    g1 = new Variant("G1, JDK 25", JDK25, "-XX:+UseG1GC");
    var shenandoah =
        new Variant(
            "Shenandoah gen", JDK25, "-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational");
    variants =
        new ArrayList<>(
            List.of(
                new Variant("G1, JDK 11", jdk11, "-XX:+UseG1GC"),
                g1,
                new Variant("ZGC", JDK25, "-XX:+UseZGC"),
                shenandoah,
                new Variant("Parallel", JDK25, "-XX:+UseParallelGC")));
    dir = Files.createTempDirectory("gc-lesson").toRealPath();
    try {
      for (var jdk : List.of(jdk11, JDK25))
        System.out.println(
            Machine.run(jdk.resolve("bin/java").toString(), "-version")
                .lines()
                .skip(1)
                .findFirst()
                .orElse("?"));
      if (which(JDK25, shenandoah.flags) == null) {
        variants.remove(shenandoah);
        System.out.println("This JDK 25 has no Shenandoah, that variant is left out.");
      }
      machine("before");
      System.out.printf(
          "plan: part 3 = %d variants x %d rounds x (%.0f warm-up + %.0f measured + %.0f closed loop"
              + " + about 3 start) s = %.0f s, part 4 = %d x %d x (%.0f + %.0f + about 3) s = %.0f"
              + " s, and ZGC once more with %.0f s%n",
          variants.size(),
          ROUNDS,
          WARM,
          MEASURE,
          CLOSED,
          variants.size() * ROUNDS * (WARM + MEASURE + CLOSED + 3),
          variants.size(),
          TIGHT_ROUNDS,
          TIGHT_WARM,
          TIGHT_MEASURE,
          variants.size() * TIGHT_ROUNDS * (TIGHT_WARM + TIGHT_MEASURE + 3),
          TIGHT_ROUNDS * (TIGHT_WARM + TIGHT_MEASURE + 3));
      if (PARTS.contains("1")) defaults();
      if (PARTS.matches(".*[234].*")) {
        long[] live = calibrate();
        if (PARTS.contains("3")) compare();
        if (PARTS.contains("4")) tight(live);
      }
      machine("after");
    } finally {
      var keep = System.getenv("LAB_LOGS");
      try (var files = Files.walk(dir)) {
        for (var f : files.sorted(Comparator.reverseOrder()).toList()) {
          if (keep != null && f.toString().endsWith(".log")) {
            Files.createDirectories(Path.of(keep));
            Files.copy(
                f,
                Path.of(keep).resolve(f.getFileName().toString()),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
          }
          Files.delete(f);
        }
      }
    }
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1

  static void defaults() throws Exception {
    section("1 what the JVM chooses by itself, and what it refuses");
    for (var jdk : List.of(jdk11, JDK25)) {
      which("P1", jdk, "nothing set");
      which("P1", jdk, "1 processor", "-XX:ActiveProcessorCount=1");
      which("P1", jdk, "2 processors", "-XX:ActiveProcessorCount=2");
      which(
          "P1",
          jdk,
          "2 processors, MaxRAM 1700m",
          "-XX:ActiveProcessorCount=2",
          "-XX:MaxRAM=1700m");
      which("P1", jdk, "1 processor, G1 set", "-XX:ActiveProcessorCount=1", "-XX:+UseG1GC");
    }
    which("P2", jdk11, "CMS", "-XX:+UseConcMarkSweepGC");
    which("P2", JDK25, "CMS", "-XX:+UseConcMarkSweepGC");
    which("P2", jdk11, "ZGC", "-XX:+UseZGC");
    which("P2", JDK25, "ZGenerational", "-XX:+UseZGC", "-XX:+ZGenerational");
    which("P2", JDK25, "Shenandoah", "-XX:+UseShenandoahGC");
    which("P2", JDK25, "two collectors", "-XX:+UseZGC", "-XX:+UseParallelGC");
    var missing = dir.resolve("missing/gc.log");
    which("P2", JDK25, "log to a missing directory", "-Xlog:gc:file=" + missing);
    var options = dir.resolve("jvm.options");
    Files.writeString(
        options, "# why: a comment line\n-XX:+UseSerialGC   # after an option\n\n-Xmx96m\n");
    which("P2", JDK25, "@file with # comments", "@" + options);
    for (var v : variants)
      if (v.jdk.equals(JDK25)) {
        var flags = new ArrayList<>(List.of(JDK25.resolve("bin/java").toString()));
        flags.addAll(List.of(v.flags));
        flags.addAll(
            List.of(
                "-Xmx" + HEAP + "m",
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:+UnlockDiagnosticVMOptions",
                "-XX:+PrintFlagsFinal",
                "-version"));
        System.out.printf(
            "P9 %-15s %s%n",
            v.name,
            Machine.run(flags.toArray(String[]::new))
                .lines()
                .filter(l ->
                    l.matches(".* UseCompressedOops .*")
                        || l.matches(".* ShenandoahPacing .*") && v.name.startsWith("Shen"))
                .map(l -> l.strip().replaceAll("\\s+", " ").replaceAll("^\\S+ | \\{.*", ""))
                .collect(Collectors.joining(", ")));
      }
  }

  static String which(Path jdk, String... flags) throws Exception {
    try (var c = new Child(jdk, List.of(flags), "Which")) {
      return c.line(20);
    }
  }

  static void which(String id, Path jdk, String what, String... flags) throws Exception {
    try (var c = new Child(jdk, List.of(flags), "Which")) {
      var line = c.line(20);
      int exit = c.process.waitFor();
      Thread.sleep(50);
      System.out.printf(
          "%s JDK %s %-28s %s%n",
          id, jdk.equals(JDK25) ? 25 : 11, what, line == null ? "exit " + exit : line);
      for (var l : c.log) System.out.println("      | " + l.replace(dir.toString(), "DIR"));
    }
  }

  // --- 2

  /** Bytes that stay alive: G1, ZGC. */
  static long[] calibrate() throws Exception {
    section("2 how much stays alive, how much a request allocates, how to count pauses");
    var run = run(g1, HEAP, RATE, 1, 3, 0, "calibrate", true);
    double bytes = run.num("bytes"), perSecond = bytes * RATE;
    System.out.printf(
        "P3 G1, JDK 25: %.0f MB stay alive in a heap of %d MB, a request allocates %.0f KB%n",
        mb(run.live), HEAP, bytes / 1024);
    System.out.printf(
        "P3 in theory: %d requests/s x %.0f KB = %.0f MB/s%n", RATE, bytes / 1024, mb(perSecond));
    System.out.printf(
        "P3 in theory: G1 may use up to 60%% of the heap for young objects, %.0f MB: at least %.2f"
            + " young collections/s%n",
        HEAP * .6, mb(perSecond) / (HEAP * .6));
    System.out.printf(
        "P3 in theory: Parallel gives them a third, %.0f MB, some of it for survivors: at least %.2f"
            + " per s%n",
        HEAP / 3.0, mb(perSecond) / (HEAP / 3.0));
    var zgc = run(variant("ZGC"), HEAP, RATE, 1, 3, 0, "calibrate", true);
    var all = new ArrayList<>(List.of(run, zgc));
    for (var v : variants)
      if (v != g1 && v != zgc.variant) all.add(run(v, HEAP, RATE, 1, 2, 0, "calibrate", true));
    for (var x : all)
      if (x.nmt != null)
        System.out.printf(
            "P7 %-15s native memory: %.1f MB for the collector itself, %.1f MB for everything"
                + " outside the heap%n",
            x.variant.name, x.nmt[0] / 1024.0, x.nmt[1] / 1024.0);
    return new long[] {run.live, zgc.live};
  }

  // --- 3

  static void compare() throws Exception {
    section(
        "3 same load for everybody: "
            + RATE
            + " requests/s, heap "
            + HEAP
            + " MB, "
            + MEASURE
            + " s measured, "
            + ROUNDS
            + " interleaved rounds");
    System.out.printf(
        "every run has %.0f requests, %.0f of them are slower than p99.9%n",
        RATE * MEASURE, RATE * MEASURE / 1000);
    var runs = rounds(ROUNDS, HEAP, WARM, MEASURE, CLOSED, "open");
    System.out.println();
    beans(runs);
    System.out.println();
    table("P5", "p50 ms", runs, r -> r.ms("p50"));
    table("P5", "p99 ms", runs, r -> r.ms("p99"));
    table("P5", "p99.9 ms", runs, r -> r.ms("p999"));
    table("P5", "slowest ms", runs, r -> r.ms("max"));
    table("P4", "longest pause ms", runs, r -> r.window.pauses().max());
    table("P4", "all pauses ms per s", runs, r -> r.window.pauses().total() / r.seconds());
    table("P3", "pauses per s", runs, r -> r.window.pauses().count() / r.seconds());
    table("P6", "CPU s per s", runs, r -> r.num("cpu") / 1000 / r.seconds());
    table("P6", "max requests/s", runs, r -> r.perSecond);
    table("P7", "footprint MB", runs, Run::footprint);
    table("P7", "RSS MB", runs, r -> r.rss);
    table("P9", "alive MB", runs, r -> mb(r.live));
  }

  /** P8: the time of the beans next to the pauses in the log, same window. */
  static void beans(List<Run> runs) {
    for (var v : variants) {
      var run =
          runs.stream().filter(r -> r.variant == v && r.died == null).findFirst().orElse(null);
      if (run == null) continue;
      var before = beans(run.r.get("before"));
      var text = new ArrayList<String>();
      long[] all = {0};
      beans(run.r.get("after"))
          .forEach((name, now) -> {
            var then = before.get(name);
            all[0] += now[1] - then[1];
            text.add("%s %d/%d ms".formatted(name, now[0] - then[0], now[1] - then[1]));
          });
      var pauses = run.window.pauses();
      System.out.printf(
          "P8 %-15s beans say %d ms (%s), the log says %d pauses, %.1f ms%n",
          v.name, all[0], String.join(", ", text), pauses.count(), pauses.total());
    }
  }

  static Map<String, long[]> beans(String text) {
    var map = new LinkedHashMap<String, long[]>();
    for (var bean : text.split(";")) {
      var p = bean.split(":");
      map.put(p[0].replace('_', ' '), new long[] {Long.parseLong(p[1]), Long.parseLong(p[2])});
    }
    return map;
  }

  // --- 4

  static void tight(long[] live) throws Exception {
    int heap = heapFor(live[0]), own = heapFor(live[1]);
    section(
        "4 same load, heap %d MB = about 1.3 x the %.0f MB that G1 on JDK 25 keeps alive, %d rounds"
            .formatted(heap, mb(live[0]), TIGHT_ROUNDS));
    rounds(TIGHT_ROUNDS, heap, TIGHT_WARM, TIGHT_MEASURE, 0, "tight");
    System.out.printf(
        "P9 the same objects are %.0f MB in ZGC, %+.0f%%. Only the heap changed, %d MB = about 1.3 x"
            + " that:%n",
        mb(live[1]), (live[1] / (double) live[0] - 1) * 100, own);
    for (int round = 1; round <= TIGHT_ROUNDS; round++)
      run(variant("ZGC"), own, RATE, TIGHT_WARM, TIGHT_MEASURE, 0, "own" + round, false);
  }

  /** A multiple of 8 MB, so that no collector has to round it. */
  static int heapFor(long live) {
    return (int) Math.ceil(mb(live) * 1.3 / 8) * 8;
  }

  static Variant variant(String name) {
    return variants.stream().filter(v -> v.name.equals(name)).findFirst().orElseThrow();
  }

  // --- running and printing

  static List<Run> rounds(
      int rounds, int heap, double warm, double measure, double closed, String name)
      throws Exception {
    var all = new ArrayList<Run>();
    for (int round = 1; round <= rounds; round++)
      for (int i = 0; i < variants.size(); i++) {
        // every round starts with another one
        var v = variants.get((i + (round - 1) * 2) % variants.size());
        all.add(run(v, heap, RATE, warm, measure, closed, name + round, false));
      }
    return all;
  }

  static Run run(
      Variant v,
      int heap,
      int rate,
      double warm,
      double measure,
      double closed,
      String name,
      boolean calibrating)
      throws Exception {
    var log = dir.resolve(name + "-" + v.name.replaceAll("[, ]+", "-") + ".log");
    var flags = new ArrayList<>(List.of("-Xms" + heap + "m", "-Xmx" + heap + "m"));
    flags.addAll(List.of(v.flags));
    // filecount=0: one file, no rotation
    flags.add("-Xlog:gc*,safepoint:file=" + log + ":uptimemillis,tags:filecount=0");
    var recording = Path.of(log.toString().replace(".log", ".jfr"));
    if (calibrating) {
      flags.add("-XX:NativeMemoryTracking=summary"); // slows the JVM down, never in parts 3 and 4
      flags.add("-XX:StartFlightRecording=filename=" + recording);
    }
    var swap = Machine.swapPages();
    System.out.printf("%-10s %-15s ", name, v.name);
    try (var c =
        new Child(v.jdk, flags, "Load", rate, ENTRIES, UPDATES, COPIES, warm, measure, closed)) {
      long pid = c.process.pid(), t = System.nanoTime();
      double limit = 3 * (warm + measure) + 20;
      var r = c.answer(limit);
      String died = null, closedDied = null;
      long[] nmt = null;
      long rss = -1, perSecond = -1, live = -1, closedFrom = 0, closedTo = -1;
      double footprint = -1;
      if (r == null)
        died = c.process.isAlive() ? "no answer in %.0f s, killed".formatted(limit) : "JVM ended";
      else if (r.containsKey("oom"))
        died = "OutOfMemoryError: " + r.get("oom") + " while " + r.get("stage");
      else {
        rss = Machine.rssMb(pid);
        footprint = Machine.footprintMb(pid);
        if (calibrating) nmt = Machine.nativeKb(v.jdk, pid);
        c.next();
        var max = c.answer(3 * closed + 30);
        if (max == null || max.containsKey("oom")) {
          closedDied = max == null ? "no answer" : "OutOfMemoryError: " + max.get("oom");
        } else {
          perSecond = Long.parseLong(max.get("perSecond"));
          closedFrom = Long.parseLong(max.get("from"));
          closedTo = Long.parseLong(max.get("to"));
          live = Machine.liveBytes(v.jdk, pid);
        }
        c.next();
        c.process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
      }
      double lived = (System.nanoTime() - t) / 1e9;
      var whole = Files.exists(log) ? GcLog.read(log) : new GcLog(List.of());
      var window = died == null ? whole.between((long) num(r, "from"), (long) num(r, "to")) : whole;
      var now = Machine.swapPages();
      var run =
          new Run(
              v,
              died,
              r,
              window,
              rss,
              footprint,
              live,
              perSecond,
              closedDied,
              nmt,
              whole.between(closedFrom, closedTo),
              window.pacing(),
              now[0] - swap[0],
              now[1] - swap[1]);
      print(run, lived, c.log);
      if (calibrating && died == null) crossCheck(v, whole, recording);
      return run;
    }
  }

  static double num(Map<String, String> r, String key) {
    return Double.parseDouble(r.get(key));
  }

  static void print(Run run, double lived, List<String> output) {
    if (run.died != null) {
      System.out.printf("DIED after %.1f s: %s%n", lived, run.died);
      output.stream().limit(6).forEach(l -> System.out.println("      | " + l));
    } else {
      System.out.printf(
          "p50 %.2f  p99 %.2f  p99.9 %.2f  max %.2f ms   not finished %.0f of %.0f   CPU %.2f s/s%n",
          run.ms("p50"),
          run.ms("p99"),
          run.ms("p999"),
          run.ms("max"),
          run.num("unfinished"),
          run.num("total"),
          run.num("cpu") / 1000 / run.seconds());
      System.out.printf(
          "%26s of that, before the request started (timer, pause, no free worker): p50 %.2f  p99 %.2f"
              + " ms%n",
          "", run.ms("late50"), run.ms("late99"));
    }
    var w = run.window;
    System.out.printf("%26s pauses: %s", "", w.pauses());
    if (run.died == null)
      System.out.printf(" = %.2f%% of the time", w.pauses().total() / run.seconds() / 10);
    System.out.printf(
        "%n%26s collections: %s%n%26s waiting: %s%n",
        "",
        collections(w),
        "",
        waiting(w)
            + (run.pacing > 0
                ? "; pacing %.0f ms, all threads together".formatted(run.pacing)
                : ""));
    if (run.died == null)
      System.out.printf(
          "%26s heap %s MB, RSS %d MB, footprint %.0f MB, alive %.0f MB, %.0f KB per request%s%n",
          "",
          run.r.get("heap"),
          run.rss,
          run.footprint,
          mb(run.live),
          run.num("bytes") / 1024,
          run.closedDied != null
              ? "%n%26s closed loop DIED: %s".formatted("", run.closedDied)
              : run.perSecond > 0
                  ? "%n%26s closed loop %d/s, waiting there: %s"
                      .formatted("", run.perSecond, waiting(run.closed))
                  : "");
    if (run.swapouts > 0)
      System.out.printf(
          "%26s SWAPPING: the whole machine wrote %d pages out and read %d during this run%n",
          "", run.swapouts, run.swapins);
  }

  static String collections(GcLog w) {
    return nonZero(
        w,
        new String[][] {
          {"young (mixed included)", "^Pause Young"},
          {"minor, whole cycle", "^Minor Collection"},
          {"young marking", "^Concurrent marking.*\\(Young\\)"},
          {"mixed", "^Pause Young.*\\(Mixed\\)"},
          {"concurrent mark cycles", "^Concurrent Mark Cycle|^Concurrent Cycle"},
          {"major, whole cycle", "^Major Collection"},
          {"old marking", "^Concurrent marking.*\\(Old\\)"},
          {"full", "^Pause Full"}
        });
  }

  static String waiting(GcLog w) {
    return nonZero(
        w,
        new String[][] {
          {"allocation stalls", "^Allocation Stall \\("},
          {"relocation stalls", "^Relocation Stall \\("},
          {"degenerated", "^Pause Degenerated"},
          {"full", "^Pause Full"},
          {"no room to copy", "^Pause.*Evacuation Failure"},
          {"no room to copy", "^To-space exhausted"}
        });
  }

  static String nonZero(GcLog w, String[][] what) {
    var found = new ArrayList<String>();
    for (var x : what) {
      var sum = w.sum(x[1]);
      if (sum.count() > 0) found.add(x[0] + " " + sum);
      // JDK 11 writes this one on a line of its own, without a duration
      else if (x[1].contains("exhausted") && w.count(x[1]) > 0)
        found.add(x[0] + " " + w.count(x[1]) + " times");
    }
    return found.isEmpty() ? "none" : String.join("; ", found);
  }

  /** The same pauses, once from the log and once from JFR. */
  static void crossCheck(Variant v, GcLog log, Path recording) throws Exception {
    int n = 0;
    double total = 0;
    for (var e : RecordingFile.readAllEvents(recording))
      if (e.getEventType().getName().equals("jdk.GCPhasePause")) {
        n++;
        total += e.getDuration().toNanos() / 1e6;
      }
    System.out.printf(
        "P4 %s, whole life of the JVM: log %s; JFR %d jdk.GCPhasePause events, %.2f ms%n",
        v.name, log.pauses(), n, total);
  }

  static void table(String id, String what, List<Run> runs, ToDoubleFunction<Run> value) {
    System.out.println(id + " " + what);
    var base = values(g1, runs, value);
    for (var v : variants) {
      var x = values(v, runs, value);
      if (x.length == 0) {
        System.out.printf("   %-15s no run reached the end%n", v.name);
        continue;
      }
      var sorted = x.clone();
      java.util.Arrays.sort(sorted);
      double median = sorted[sorted.length / 2];
      var verdict = "";
      if (v != g1 && base.length > 0) {
        var b = base.clone();
        java.util.Arrays.sort(b);
        double low = b[0], high = b[b.length - 1], middle = b[b.length / 2];
        verdict =
            x.length < 2
                ? "one round, no verdict"
                : sorted[0] > high || sorted[sorted.length - 1] < low
                    ? "%+.0f%% against G1, JDK 25".formatted((median / middle - 1) * 100)
                    : "no difference to G1, JDK 25";
      }
      var f = median >= 100 ? "%.0f" : "%.2f";
      System.out.printf(
          "   %-15s %8s  [%s to %s]  raw %s  %s%n",
          v.name,
          f.formatted(median),
          f.formatted(sorted[0]),
          f.formatted(sorted[sorted.length - 1]),
          java.util.Arrays.stream(x).mapToObj(f::formatted).collect(Collectors.joining(" ")),
          verdict);
    }
  }

  static double[] values(Variant v, List<Run> runs, ToDoubleFunction<Run> value) {
    return runs.stream()
        .filter(r -> r.variant == v && r.died == null)
        .mapToDouble(value)
        .filter(x -> x >= 0) // -1: could not be read, or died in the closed loop
        .toArray();
  }

  static void machine(String when) {
    var pages = Machine.swapPages();
    System.out.printf(
        "%s: load %s, swap used %.0f MB, swapouts %d, swapins %d pages since boot%n",
        when, Machine.load(), Machine.swapUsedMb(), pages[0], pages[1]);
  }

  static double mb(double bytes) {
    return bytes / 1024 / 1024;
  }

  static void section(String title) {
    System.out.printf("%n== %s%n", title);
  }

  static Path java11Home() throws Exception {
    var home = System.getenv("JAVA11_HOME");
    if (home == null && Files.isExecutable(Path.of("/usr/libexec/java_home")))
      home = Machine.run("/usr/libexec/java_home", "-F", "-v", "11");
    if (home == null || !Files.isExecutable(Path.of(home, "bin/java")))
      throw new IllegalStateException("JDK 11 not found, set JAVA11_HOME");
    return Path.of(home);
  }
}
