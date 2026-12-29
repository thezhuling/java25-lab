package lab.server;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Tomcat 11 with platform and with virtual threads: what is the next limit once threads are not,
 * and what does it cost in memory? Measure with bin/lock bin/lesson 19-server. LAB_SMALL=1 only
 * checks that the program works: one round, short windows. The whole run is long, so measure in
 * three goes: LAB_PART=1, LAB_PART=23 and LAB_PART=45. Without LAB_PART it runs 1, 2 and 3.
 * LAB_CHECK=modern/target/modern.jar checks the exercise.
 */
public class ServerLab {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int WAIT_MS = 200,
      KB = 200,
      WINDOW_MS = SMALL ? 400 : 1000,
      CORES = Runtime.getRuntime().availableProcessors();
  static final int CROWD = 3000;

  static final String PLATFORM = "--spring.threads.virtual.enabled=false",
      VIRTUAL = "--spring.threads.virtual.enabled=true";

  /**
   * By default Tomcat closes a connection after 100 requests; reconnecting is not what we want to
   * measure.
   */
  static final String KEEP = "--server.tomcat.max-keep-alive-requests=-1";

  record Variant(String name, int threads, List<String> jvm, List<String> properties) {}

  record Point(
      int connections,
      double rps,
      double p50,
      double p99,
      long errors,
      long noConnection,
      double serverCpu,
      double clientCpu,
      double allocatedKb,
      double gcMs,
      double rss,
      double committed,
      double live,
      double idle,
      long holding,
      long threads,
      String firstError) {
    double heap() {
      return live - idle;
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      var rest = Arrays.copyOfRange(args, 1, args.length);
      if (args[0].equals("app")) App.run(rest);
      else Load.run(rest);
      Runtime.getRuntime().halt(0);
    }
    if (System.getenv("LAB_CHECK") != null) {
      ModernCheck.run(Path.of(System.getenv("LAB_CHECK")));
      return;
    }
    long t0 = System.nanoTime();
    if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
    machine();
    var part = System.getenv().getOrDefault("LAB_PART", "123");
    if (part.contains("1")) throughput();
    if (part.contains("2")) memory();
    if (part.contains("3")) Limits.run();
    if (part.contains("4")) Http2.run();
    if (part.contains("5")) garbage();
    machine();
    if (part.equals("123"))
      System.out.println(
          "not run: LAB_PART=45, HTTP/2, and why 3000 virtual threads took 1 GB in the preparation"
              + " run");
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1

  static void throughput() throws Exception {
    section(
        "1 throughput: every request waits "
            + WAIT_MS
            + " ms and holds no data, server -Xms2g -Xmx2g");
    var levels = SMALL ? new int[] {300, 5000} : new int[] {300, 1000, 3000, 5000};
    for (int c : levels)
      System.out.printf(
          "in theory %5d connections: platform min(%d, 200) / 0.2 s = %d/s, latency %d ms; virtual"
              + " %d / 0.2 s = %d/s, latency 200 ms%n",
          c, c, Math.min(c, 200) * 5, Math.max(200, c), c, c * 5);
    var heap = List.of("-Xms2g", "-Xmx2g");
    var platform = new Variant("platform, 200 threads", 200, heap, List.of(PLATFORM, KEEP));
    var virtual = new Variant("virtual", Integer.MAX_VALUE, heap, List.of(VIRTUAL, KEEP));
    histogram = true;
    var result =
        rounds(SMALL ? 1 : 2, "P1 P2", "/work?kb=0&ms=" + WAIT_MS, levels, platform, virtual);
    histogram = false;
    System.out.println();
    for (int i = 0; i < levels.length; i++) {
      int at = i;
      var p = result.get(platform).stream().map(r -> r.get(at)).toList();
      var v = result.get(virtual).stream().map(r -> r.get(at)).toList();
      System.out.printf(
          "P1 %5d connections, requests/s  platform %s  virtual %s = %.0f%% of theory%n",
          levels[i],
          show(p, Point::rps),
          show(v, Point::rps),
          100 * median(v, Point::rps) / (levels[i] * 5));
      compare("P1       virtual / platform", v, p, Point::rps);
      System.out.printf(
          "P2       virtual: CPU of the server %s %%, of the client %s %%, of %d %%; failed"
              + " requests %d%n",
          show(v, Point::serverCpu),
          show(v, Point::clientCpu),
          CORES * 100,
          v.stream().mapToLong(Point::errors).sum());
      System.out.printf(
          "P4       live heap above idle, per connection: platform %.0f KB, virtual %.0f KB%n",
          1024 * median(p, Point::heap) / levels[i], 1024 * median(v, Point::heap) / levels[i]);
    }
  }

  // --- 2

  static void memory() throws Exception {
    section(
        "2 memory: the same wait, but every request holds "
            + KB
            + " KB while it waits, server -Xms2g -Xmx2g");
    for (int c : new int[] {200, 1000, CROWD, 5000})
      System.out.printf("in theory %5d requests in flight x %d KB = %d MB%n", c, KB, c * KB / 1024);
    var path = "/work?kb=" + KB + "&ms=" + WAIT_MS;
    var heap = List.of("-Xms2g", "-Xmx2g");
    var limited = new ArrayList<>(heap);
    limited.add("-Dlab.limit=200");
    var platform = new Variant("platform,  200 threads", 200, heap, List.of(PLATFORM, KEEP));
    var many =
        new Variant(
            "platform, " + CROWD + " threads",
            CROWD,
            heap,
            List.of(PLATFORM, KEEP, "--server.tomcat.threads.max=" + CROWD));
    var virtual = new Variant("virtual", Integer.MAX_VALUE, heap, List.of(VIRTUAL, KEEP));
    var gated = new Variant("virtual, 200 in flight", 200, limited, List.of(VIRTUAL, KEEP));
    var result =
        rounds(SMALL ? 1 : 2, "P3", path, new int[] {CROWD}, platform, many, virtual, gated);
    System.out.println();
    result.forEach((v, r) -> {
      var points = r.stream().map(List::getFirst).toList();
      System.out.printf(
          "P3 %-24s %d connections: live heap %s MB, RSS %s MB, requests/s %s%n",
          v.name,
          CROWD,
          show(points, Point::live),
          show(points, Point::rss),
          show(points, Point::rps));
    });
    compare(
        "P3 live heap, platform with " + CROWD + " threads / virtual",
        first(result.get(many)),
        first(result.get(virtual)),
        Point::live);
    compare(
        "P3 RSS, platform with " + CROWD + " threads / virtual",
        first(result.get(many)),
        first(result.get(virtual)),
        Point::rss);

    System.out.println("\nlive heap of one virtual-thread server while the concurrency grows:");
    rounds(
        1, "P3", path, SMALL ? new int[] {300, 5000} : new int[] {300, 1000, 3000, 5000}, virtual);

    var small = "-Xmx512m";
    int limit = 1000;
    System.out.printf(
        "%nthe same %d connections with %s; in theory all of them need %d MB, %d of them need %d"
            + " MB%n",
        CROWD, small, CROWD * KB / 1024, limit, limit * KB / 1024);
    rounds(
        1,
        "P6",
        path,
        new int[] {CROWD},
        new Variant("platform,  200 threads", 200, List.of(small), List.of(PLATFORM, KEEP)),
        new Variant(
            "virtual, " + limit + " in flight",
            limit,
            List.of(small, "-Dlab.limit=" + limit),
            List.of(VIRTUAL, KEEP)),
        new Variant("virtual", Integer.MAX_VALUE, List.of(small), List.of(VIRTUAL, KEEP)));
  }

  // --- 5, optional: where did the 1 GB of the preparation run come from?

  static void garbage() throws Exception {
    section(
        "5 optional: "
            + CROWD
            + " connections, every request calls a service that needs 500 ms (RestClient, JDK"
            + " HttpClient)");
    var platform = new Variant("platform, -Xmx1g", 200, List.of("-Xmx1g"), List.of(PLATFORM, KEEP));
    var virtual =
        new Variant(
            "virtual,  -Xmx1g", Integer.MAX_VALUE, List.of("-Xmx1g"), List.of(VIRTUAL, KEEP));
    var small =
        new Variant(
            "virtual,  -Xmx512m", Integer.MAX_VALUE, List.of("-Xmx512m"), List.of(VIRTUAL, KEEP));
    var result =
        rounds(
            SMALL ? 1 : 2, "P5", "/call?ms=500&port=", new int[] {CROWD}, platform, virtual, small);
    System.out.println();
    result.forEach((v, r) ->
        System.out.printf(
            "P5 %-19s RSS %s MB, live heap %s MB, requests/s %s%n",
            v.name,
            show(first(r), Point::rss),
            show(first(r), Point::live),
            show(first(r), Point::rps)));
    compare(
        "P5 RSS, -Xmx1g / -Xmx512m",
        first(result.get(virtual)),
        first(result.get(small)),
        Point::rss);
    compare(
        "P5 requests/s, -Xmx1g / -Xmx512m",
        first(result.get(virtual)),
        first(result.get(small)),
        Point::rps);
  }

  // --- one variant is one server JVM and one client JVM; rounds are interleaved

  static boolean histogram;

  static Map<Variant, List<List<Point>>> rounds(
      int rounds, String prediction, String path, int[] levels, Variant... variants)
      throws Exception {
    var result = new LinkedHashMap<Variant, List<List<Point>>>();
    for (var v : variants) result.put(v, new ArrayList<>());
    for (int r = 0; r < rounds; r++)
      for (var v : r % 2 == 0 ? List.of(variants) : List.of(variants).reversed()) {
        var args = new ArrayList<>(List.of("app"));
        args.addAll(v.properties);
        try (var server = new Proc(v.jvm, args.toArray(String[]::new));
            var load = new Proc(List.of("-Xmx512m"), "load", server.hello.get("port"))) {
          var target = path.endsWith("port=") ? path + load.ask("downstream").get("port") : path;
          // warm up without data and without a queue, then let the heap settle
          load.ask(
              "open 100 " + target.replaceAll("kb=\\d+", "kb=0").replaceAll("ms=\\d+", "ms=5"));
          Thread.sleep(SMALL ? 300 : 1000);
          load.ask("stop");
          double idle = mb(server.ask("live"), "live");
          var points = new ArrayList<Point>();
          for (int level : levels) {
            var p = point(server, load, target, level, v, idle);
            points.add(p);
            System.out.printf(
                "%s round %d %-24s %5d connections: %6.0f/s p50 %5.0f p99 %5.0f ms, failed requests"
                    + " %d, connects %d | CPU server %4.0f%% client %4.0f%% | live %4.0f MB, idle"
                    + " %3.0f MB, holding %4d | heap %4.0f MB, RSS %4.0f MB, GC pauses %.0f ms,"
                    + " %3.0f KB allocated per request, %d platform threads%s%n",
                prediction,
                r + 1,
                v.name,
                level,
                p.rps,
                p.p50,
                p.p99,
                p.errors,
                p.noConnection,
                p.serverCpu,
                p.clientCpu,
                p.live,
                p.idle,
                p.holding,
                p.committed,
                p.rss,
                p.gcMs,
                p.allocatedKb,
                p.threads,
                p.errors + p.noConnection > 0 ? ", first error " + p.firstError : "");
          }
          result.get(v).add(points);
          if (histogram && r == 0 && v.threads == Integer.MAX_VALUE) {
            server.log.clear();
            var h = server.ask("histogram");
            System.out.printf(
                "%s what is alive in this server with %d connections, %s of them waiting in the"
                    + " controller:%n",
                prediction, levels[levels.length - 1], h.get("holding"));
            List.copyOf(server.log).forEach(l -> System.out.println("     " + l));
          }
          var oom =
              List.copyOf(server.log).stream().filter(l -> l.contains("OutOfMemoryError")).toList();
          if (!oom.isEmpty())
            System.out.printf(
                "%s round %d %-24s OutOfMemoryError in %d log lines, the server JVM %s%n",
                prediction,
                r + 1,
                v.name,
                oom.size(),
                server.process.isAlive()
                    ? "is still running"
                    : "has ended with " + server.process.exitValue());
          oom.stream()
              .map(l -> l.substring(0, Math.min(180, l.length())))
              .distinct()
              .limit(4)
              .forEach(l -> System.out.println("     " + l));
        }
      }
    return result;
  }

  static Point point(Proc server, Proc client, String path, int connections, Variant v, double idle)
      throws Exception {
    client.ask("open " + connections + " " + path);
    boolean call = path.startsWith("/call"),
        memory = path.contains("kb=" + KB),
        small = v.jvm.contains("-Xmx512m");
    // for the latency, wait until the queue has reached its final length: one full latency; the
    // heap is there sooner
    Thread.sleep(
        call
            ? 2500
            : memory
                ? 1700
                : 900
                    + Math.max(
                        WAIT_MS, WAIT_MS * (connections / Math.min(connections, v.threads))));
    var before = server.ask("count", 5);
    var w = client.ask("window " + (call ? 2 : small ? 2 : 1) * WINDOW_MS);
    var after = before == null ? null : server.ask("count", 5);
    long rss = server.rss();
    var live = after == null ? null : server.ask("live", 5);
    if (live == null) {
      return new Point(
          connections,
          num(w, "rps"),
          num(w, "p50"),
          num(w, "p99"),
          (long) num(w, "errors"),
          (long) num(w, "noConnection"),
          Double.NaN,
          num(w, "cpu"),
          Double.NaN,
          Double.NaN,
          rss,
          Double.NaN,
          Double.NaN,
          idle,
          -1,
          -1,
          w.get("first") + ", the server does not answer its control channel any more");
    }
    double seconds = (num(after, "t") - num(before, "t")) / 1e9,
        requests = Math.max(1, num(w, "rps") * seconds);
    return new Point(
        connections,
        num(w, "rps"),
        num(w, "p50"),
        num(w, "p99"),
        (long) num(w, "errors"),
        (long) num(w, "noConnection"),
        (num(after, "cpu") - num(before, "cpu")) / seconds / 1e7,
        num(w, "cpu"),
        (num(after, "allocated") - num(before, "allocated")) / requests / 1024,
        num(after, "gcMs") - num(before, "gcMs"),
        rss,
        mb(after, "committed"),
        mb(live, "live"),
        idle,
        (long) num(live, "holding"),
        (long) num(after, "threads"),
        w.get("first"));
  }

  // --- numbers

  static double num(Map<String, String> a, String key) {
    return Double.parseDouble(a.get(key));
  }

  static double mb(Map<String, String> a, String key) {
    return num(a, key) / (1 << 20);
  }

  static List<Point> first(List<List<Point>> rounds) {
    return rounds.stream().map(List::getFirst).toList();
  }

  static double median(List<Point> v, ToDoubleFunction<Point> f) {
    var s = v.stream().mapToDouble(f).sorted().toArray();
    return (s[(s.length - 1) / 2] + s[s.length / 2]) / 2;
  }

  static String show(List<Point> v, ToDoubleFunction<Point> f) {
    var s = v.stream().mapToDouble(f).summaryStatistics();
    return "%.0f (%.0f .. %.0f)".formatted(median(v, f), s.getMin(), s.getMax());
  }

  static void compare(String what, List<Point> x, List<Point> y, ToDoubleFunction<Point> f) {
    var a = x.stream().mapToDouble(f).summaryStatistics();
    var b = y.stream().mapToDouble(f).summaryStatistics();
    boolean overlap = a.getMin() <= b.getMax() && b.getMin() <= a.getMax();
    System.out.printf(
        "%s: %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.2f times".formatted(median(x, f) / median(y, f)));
  }

  /**
   * What the machine allows, and whether it is short of memory: with a growing swap, RSS is too
   * low.
   */
  static void machine() throws Exception {
    System.out.println();
    for (var command :
        List.of(
            List.of(
                "sysctl",
                "hw.ncpu",
                "hw.memsize",
                "kern.ipc.somaxconn",
                "kern.num_taskthreads",
                "net.inet.ip.portrange.first",
                "net.inet.ip.portrange.last",
                "vm.swapusage",
                "vm.loadavg"),
            List.of("sh", "-c", "echo files per process, ulimit -n: $(ulimit -n)"))) {
      try {
        var p = new ProcessBuilder(command).redirectErrorStream(true).start();
        System.out.print(
            "machine: "
                + new String(p.getInputStream().readAllBytes()).strip().replace("\n", ", ")
                + "\n");
      } catch (java.io.IOException e) {
        System.out.println("machine: no " + command.getFirst());
      }
    }
    System.out.println("machine: files this JVM may open: " + App.files());
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
