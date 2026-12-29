package lab.headers;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/// Compact object headers: real sizes of objects, then the same service with the switch off and on.
///
/// ```
/// bin/lock bin/lesson 38-object-headers
/// LAB_SMALL=1 bin/lesson 38-object-headers
/// LAB_PART=1 bin/lesson 38-object-headers
/// ```
///
/// `LAB_PART` picks from 1 sizes, 2 service, 3 locks, 4 data structures. The collector is always
/// G1, except in P4, which only asks whether the switch works.
public class Main {
  static final boolean SMALL = System.getenv("LAB_SMALL") != null;
  static final String ON = "-XX:+UseCompactObjectHeaders", OFF = "-XX:-UseCompactObjectHeaders";

  /** Lets us set, and read, UseObjectMonitorTable. */
  static final String UNLOCK = "-XX:+UnlockDiagnosticVMOptions";

  static final int ROUNDS =
      Integer.parseInt(System.getenv().getOrDefault("LAB_ROUNDS", SMALL ? "1" : "3"));

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      switch (args[0]) {
        case "driver" -> driver();
        case "layout" -> Layout.run(Arrays.copyOfRange(args, 1, args.length));
        case "locks" -> Locks.run();
        case "app" -> App.run();
        case "guess" -> ModernCheck.sizes(args);
        default -> throw new IllegalArgumentException(args[0]);
      }
      return;
    }
    // once more with a small heap: java -jar would give the load generator a quarter of the machine
    var driver =
        new ProcessBuilder(
                Jvm.tool("java"),
                "-Xmx200m",
                "-XX:+UseSerialGC",
                "-cp",
                Jvm.JAR,
                "lab.headers.Main",
                "driver")
            .inheritIO()
            .start();
    Runtime.getRuntime().addShutdownHook(new Thread(driver::destroy));
    System.exit(driver.waitFor());
  }

  static void driver() throws Exception {
    var check = System.getenv("LAB_CHECK");
    if (check != null) System.exit(ModernCheck.run(Path.of(check)));
    var parts = System.getenv().getOrDefault("LAB_PART", "1234");
    long start = System.nanoTime();
    machine();
    if (parts.contains("1")) sizes();
    seconds(start);
    if (parts.contains("2")) service();
    seconds(start);
    if (parts.contains("3")) locks();
    seconds(start);
    if (parts.contains("4")) rows();
    machine();
    seconds(start);
  }

  static void seconds(long start) {
    System.out.printf("-- after %.0f s%n", (System.nanoTime() - start) / 1e9);
  }

  static void machine() throws Exception {
    var swap =
        new String(
                new ProcessBuilder("sysctl", "-n", "vm.swapusage")
                    .start()
                    .getInputStream()
                    .readAllBytes())
            .strip();
    System.out.printf(
        "JDK %s, load average %.2f, swap %s%n",
        System.getProperty("java.runtime.version"),
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage(),
        swap);
  }

  static List<String> agent(String... options) {
    var all = new ArrayList<>(List.of("-Xmx256m", "-XX:+UseG1GC"));
    all.addAll(List.of(options));
    all.add("-javaagent:" + Jvm.JAR);
    return all;
  }

  static void sizes() throws Exception {
    System.out.println("\n== 1. Sizes in bytes, header of 12 / header of 8 ==");
    table("P1", "references of 4 bytes", agent(OFF), agent(ON));
    System.out.println("P2 where the fields are (offset name)");
    for (var flag : List.of(OFF, ON))
      for (var r : Jvm.results(agent(flag), "layout", "offsets"))
        System.out.printf(
            "P2   %-8s %-7s %s%n",
            r.get("name"), flag.equals(ON) ? "8" : "12", r.get("layout").replace('_', ' '));
    var loaded = new ArrayList<Map<String, Long>>();
    for (var flag : List.of(OFF, ON)) {
      var r = Jvm.results(agent(flag), "layout", "all");
      System.out.printf(
          "P2 %s: the sum by hand is right for %d of %d loaded classes, not for %s%n",
          flag,
          Long.parseLong(r.get(0).get("seen")) - Long.parseLong(r.get(0).get("wrong")),
          Long.parseLong(r.get(0).get("seen")),
          r.get(0).get("names"));
      System.out.println(
          "P2      those have fields that reflection hides or the JVM adds, or @Contended padding");
      var sizes = new HashMap<String, Long>();
      for (var pair : r.get(1).get("classes").split(","))
        sizes.put(
            pair.substring(0, pair.indexOf(':')),
            Long.parseLong(pair.substring(pair.indexOf(':') + 1)));
      loaded.add(sizes);
    }
    var saved = new java.util.TreeMap<Long, Integer>();
    loaded
        .get(0)
        .forEach((name, size) -> {
          var other = loaded.get(1).get(name);
          if (other != null) saved.merge(size - other, 1, Integer::sum);
        });
    System.out.println("P2 bytes saved = number of classes: " + saved);
    table(
        "P3",
        "references of 8 bytes, -XX:-UseCompressedOops",
        agent(OFF, "-XX:-UseCompressedOops"),
        agent(ON, "-XX:-UseCompressedOops"));
    for (var options :
        List.of(
            List.<String>of(),
            List.of(ON),
            List.of(ON, "-XX:-UseCompressedOops"),
            List.of(ON, "-XX:-UseCompressedClassPointers"),
            List.of(ON, "-XX:+UseZGC"),
            List.of(ON, "-XX:+UseShenandoahGC"),
            List.of(ON, "-XX:+UseParallelGC"),
            List.of(ON, "-XX:+UseSerialGC"))) {
      var child = new ArrayList<>(List.of("-Xmx256m", UNLOCK));
      child.addAll(options);
      System.out.println("P4 " + (options.isEmpty() ? "no option" : String.join(" ", options)));
      for (var r : Jvm.results(child, "layout", "flags"))
        System.out.println("P4      " + r.values().iterator().next());
    }
    for (var flag : List.of(OFF, ON)) {
      var r = Jvm.results(agent(flag), "layout", "states").getFirst();
      System.out.printf(
          "P5 %s: new Object() %s, with a hash code %s, locked %s, with a full monitor %s%n",
          flag, r.get("fresh"), r.get("hashed"), r.get("locked"), r.get("inflated"));
    }
  }

  static void table(String id, String what, List<String> off, List<String> on) throws Exception {
    System.out.println(id + " " + what);
    System.out.printf(
        "%s %-14s %6s %6s  %-13s %-13s %-13s %-13s %s%n",
        id, "", "data", "mod 8", "by hand", "getObjectSize", "histogram", "allocated", "saved");
    var a = Jvm.results(off, "layout", "sizes");
    var b = Jvm.results(on, "layout", "sizes");
    int wrong = 0;
    for (int i = 0; i < a.size(); i++) {
      var x = a.get(i);
      var y = b.get(i);
      int data = Integer.parseInt(x.get("data"));
      for (var m : List.of(x, y))
        for (var method : List.of("size", "histogram", "allocated"))
          if (!m.get(method).equals(m.get("hand"))) wrong++;
      System.out.printf(
          "%s %-14s %6d %6d  %-13s %-13s %-13s %-13s %d%n",
          id,
          x.get("name"),
          data,
          data % 8,
          x.get("hand") + " / " + y.get("hand"),
          x.get("size") + " / " + y.get("size"),
          x.get("histogram") + " / " + y.get("histogram"),
          x.get("allocated") + " / " + y.get("allocated"),
          Long.parseLong(x.get("size")) - Long.parseLong(y.get("size")));
    }
    System.out.println(id + " measurements that differ from the sum by hand: " + wrong);
  }

  // ---- the service

  static final int HEAP = SMALL ? 256 : 1024;

  /** Fixed, or G1 resizes it on its own and the number of collections says nothing. */
  static final int YOUNG = HEAP / 8;

  static final int QUOTES = SMALL ? 8_000 : 40_000, BODIES = SMALL ? 2_800 : 14_000;
  static final int CONNECTIONS = 8;

  /** Metric to values, one per round. */
  static final class Samples extends LinkedHashMap<String, List<Double>> {
    void add(String metric, double value) {
      computeIfAbsent(metric, _ -> new ArrayList<>()).add(value);
    }
  }

  static void service() throws Exception {
    System.out.printf(
        "%n== 2. The same service, -Xms%dm -Xmx%dm -Xmn%dm, G1, %d rounds ==%n",
        HEAP, HEAP, YOUNG, ROUNDS);
    long before = Shapes.offerByHand(12), after = Shapes.offerByHand(8);
    System.out.printf(
        "P6 by hand, one Offer with all it owns: %d / %d bytes, so %d offers should save %.1f MB%n",
        before,
        after,
        QUOTES * App.OFFERS,
        (before - after) * (double) QUOTES * App.OFFERS / (1 << 20));
    System.out.printf(
        "P6 by hand, one body of %d bytes: %d / %d%n",
        App.BODY,
        Sizes.arrayByHand(byte.class, App.BODY, 12, 4),
        Sizes.arrayByHand(byte.class, App.BODY, 8, 4));
    var samples = new HashMap<String, Samples>();
    for (int round = 0; round < ROUNDS; round++)
      for (var data : List.of("offers", "bodies"))
        for (var flag : round % 2 == 0 ? List.of(OFF, ON) : List.of(ON, OFF))
          measure(data, flag, samples);
    compare("P6", "empty Boot service", samples.get("empty" + OFF), samples.get("empty" + ON));
    for (var data : List.of("offers", "bodies"))
      compare("P6 P7", "cache of " + data, samples.get(data + OFF), samples.get(data + ON));
  }

  static void measure(String data, String flag, Map<String, Samples> samples) throws Exception {
    var empty = samples.computeIfAbsent("empty" + flag, _ -> new Samples());
    var full = samples.computeIfAbsent(data + flag, _ -> new Samples());
    int keys = data.equals("offers") ? QUOTES : BODIES;
    try (var app =
        new Jvm(
            List.of(
                "-Xms" + HEAP + "m",
                "-Xmx" + HEAP + "m",
                "-Xmn" + YOUNG + "m",
                "-XX:+UseG1GC",
                flag,
                "-cp",
                Jvm.JAR,
                "lab.headers.Main",
                "app"))) {
      int port = Integer.parseInt(app.await("PORT (\\d+);"));
      Load.once(port, "/ping");
      var live = app.live();
      empty.add("live MB", live.bytes() / 1048576.0);
      empty.add("bytes per object", live.bytes() / (double) live.count());
      empty.add("RSS MB", app.rss());
      double idle = live.bytes() / 1048576.0;
      Load.once(port, "/fill/" + data + "/" + keys);
      window(app, port, "/" + data + "/", keys, SMALL ? 1500 : 2500, SMALL ? 1500 : 3500, full);
      full.add("RSS MB", app.rss());
      live = app.live();
      full.add("live MB", live.bytes() / 1048576.0);
      full.add("live MB without the empty service", live.bytes() / 1048576.0 - idle);
      full.add("bytes per object", live.bytes() / (double) live.count());
      if (!String.valueOf(flag.equals(ON)).equals(app.option("UseCompactObjectHeaders")))
        throw new IllegalStateException("the switch has no effect");
      // last, because by now the code that all requests share is compiled
      var plain = new Samples();
      window(app, port, "/ping", 1, 500, 1000, plain);
      for (var metric : List.of("requests per s", "allocated bytes per request"))
        full.add("/ping: " + metric, plain.get(metric).getFirst());
    }
  }

  static void window(Jvm app, int port, String path, int keys, int warm, int ms, Samples to)
      throws Exception {
    Load.run(port, path, keys, CONNECTIONS, warm);
    var before = app.counters();
    var result = Load.run(port, path, keys, CONNECTIONS, ms);
    var used = app.counters().minus(before);
    to.add("requests per s", result.perSecond());
    to.add("allocated bytes per request", used.allocated() / (double) result.requests());
    to.add("CPU us per request", used.cpu() / 1e3 / result.requests());
    to.add("collections in the window", used.gcs());
    to.add(
        "by hand: bytes / young generation",
        used.allocated() / (double) result.requests() * 1e6 / (YOUNG * 1048576.0));
    to.add("collections per million requests", used.gcs() * 1e6 / result.requests());
    to.add("GC pause ms per million requests", used.gcMs() * 1e6 / result.requests());
  }

  static void compare(String id, String what, Samples off, Samples on) {
    System.out.println(id + " " + what);
    for (var metric : off.keySet()) line(id, metric, off.get(metric), on.get(metric));
  }

  static void line(String id, String metric, List<Double> off, List<Double> on) {
    Function<List<Double>, double[]> sorted =
        list -> list.stream().mapToDouble(d -> d).sorted().toArray();
    double[] a = sorted.apply(off), b = sorted.apply(on);
    double x = a[a.length / 2], y = b[b.length / 2];
    boolean apart = a[a.length - 1] < b[0] || b[b.length - 1] < a[0];
    System.out.printf(
        "%s   %-36s off %s  on %s  %s%n",
        id,
        metric,
        raw(off),
        raw(on),
        a.length < 3
            ? "too few rounds, no verdict"
            : apart ? "%+.1f%%".formatted((y - x) / x * 100) : "no difference");
  }

  static String raw(List<Double> values) {
    return values.stream()
        .map(v ->
            v >= 1000 ? "%.0f".formatted(v) : v >= 100 ? "%.1f".formatted(v) : "%.2f".formatted(v))
        .toList()
        .toString();
  }

  // ---- locks

  static void locks() throws Exception {
    System.out.println("\n== 3. Locks, ns per synchronized block, median of 15 in each JVM ==");
    var variants = new LinkedHashMap<String, List<String>>();
    variants.put("off", List.of(OFF));
    variants.put("off + monitor table", List.of(OFF, "-XX:+UseObjectMonitorTable"));
    variants.put("on", List.of(ON));
    var samples = new LinkedHashMap<String, Samples>();
    for (int round = 0; round < ROUNDS; round++) {
      var order = new ArrayList<>(variants.keySet());
      java.util.Collections.rotate(order, round);
      for (var name : order) {
        var options =
            new ArrayList<>(
                List.of("-Xmx256m", "-XX:+UseG1GC", UNLOCK, "-XX:NativeMemoryTracking=summary"));
        options.addAll(variants.get(name));
        var r = Jvm.results(options, "locks").getLast();
        var s = samples.computeIfAbsent(name, _ -> new Samples());
        s.add("nobody waits", Double.parseDouble(r.get("plain")));
        s.add("1 full monitor", Double.parseDouble(r.get("one")));
        s.add("8 full monitors in turn", Double.parseDouble(r.get("eight")));
        s.add("1024 full monitors in turn", Double.parseDouble(r.get("many")));
        s.add("native bytes per full monitor", Double.parseDouble(r.get("monitor")));
        if (!r.get("table").equals("" + !name.equals("off")))
          throw new IllegalStateException("UseObjectMonitorTable is " + r.get("table"));
      }
    }
    for (var other : List.of("off + monitor table", "on")) {
      System.out.println("P8 off against " + other);
      for (var metric : samples.get("off").keySet())
        line("P8", metric, samples.get("off").get(metric), samples.get(other).get(metric));
    }
  }

  // ---- data structures

  static void rows() throws Exception {
    System.out.println("\n== 4. One row of (long, int, text), bytes with all it owns ==");
    var off = Jvm.results(List.of("-Xmx512m", "-XX:+UseG1GC", OFF), "layout", "rows").getFirst();
    var on = Jvm.results(List.of("-Xmx512m", "-XX:+UseG1GC", ON), "layout", "rows").getFirst();
    System.out.printf(
        "P9 record with a String of its own  %s / %s%n", off.get("text"), on.get("text"));
    System.out.printf(
        "P9 record with an enum              %s / %s%n", off.get("enum"), on.get("enum"));
    System.out.printf(
        "P9 three primitive arrays           %s / %s%n", off.get("arrays"), on.get("arrays"));
  }
}
