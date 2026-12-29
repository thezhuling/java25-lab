package lab.faults;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.ToDoubleFunction;

/**
 * Lesson 25: one supplier in trouble. What the whole search looks like, how to tell the faults
 * apart, and the one change that helps most.
 */
public class HttpFaults {
  static final boolean SMALL = System.getenv("LAB_SMALL") != null;

  /**
   * In one round every case runs at the same time, each with its own service and its own suppliers.
   * LAB_SERIAL=1 runs them one after the other, which takes much longer.
   */
  static final int
      ROUNDS = Integer.parseInt(System.getenv().getOrDefault("LAB_ROUNDS", SMALL ? "1" : "3")),
      FAULT = Integer.parseInt(System.getenv().getOrDefault("LAB_FAULT", "7000")),
      AFTER = 1500,
      BURST = 200;

  interface Fault {
    int start(Supplier[] s);
  }

  record Case(String variant, String name, int burst, int during, int after, Fault fault) {
    String id() {
      return variant + ", " + name;
    }
  }

  static final Fault LATE =
      s -> {
        s[1].latency = Supplier.STUCK;
        return 0;
      };
  static final Fault SLOWER =
      s -> {
        s[1].latency = 500;
        return 0;
      };
  static final List<Case> CASES =
      List.of(
          new Case("shared", "headers late", 0, FAULT, AFTER, LATE),
          new Case(
              "shared",
              "body in drips",
              0,
              FAULT,
              AFTER,
              s -> {
                s[1].drips = true;
                return 0;
              }),
          new Case("shared", "open connections silent", 15, 3000, 500, s -> s[1].freezeOpen()),
          new Case(
              "shared",
              "open connections reset",
              15,
              1500,
              500,
              s -> 1000 * s[1].resetOpen() + s[2].resetOpen()),
          new Case(
              "shared",
              "503 at once",
              0,
              2000,
              AFTER,
              s -> {
                s[1].status = 503;
                return 0;
              }),
          new Case("shared", "healthy, 500 ms", 0, 5000, 500, SLOWER),
          new Case("split", "headers late", 0, FAULT, AFTER, LATE),
          new Case("split", "healthy, 500 ms", 0, 5000, 500, SLOWER),
          new Case("shared+wait", "headers late", 0, FAULT, AFTER, LATE),
          new Case("split+wait", "headers late", 0, FAULT, AFTER, LATE),
          new Case("apache", "headers late", 0, FAULT, 3000, LATE));
  static final Map<String, String[]> VARIANTS = new LinkedHashMap<>();

  static {
    VARIANTS.put("shared", new String[] {"jdk"});
    VARIANTS.put("split", new String[] {"jdk", "--lab.split=true"});
    VARIANTS.put("shared+wait", new String[] {"jdk", "--lab.slot-wait=300"});
    VARIANTS.put("split+wait", new String[] {"jdk", "--lab.split=true", "--lab.slot-wait=300"});
    VARIANTS.put("apache", new String[] {"http-components"});
  }

  public static void main(String[] args) {
    try {
      run();
    } catch (Throwable e) {
      e.printStackTrace(System.out);
      System.exit(1);
    } // the suppliers would keep the JVM alive
    System.exit(0);
  }

  static void run() throws Exception {
    System.setProperty("sun.net.httpserver.nodelay", "true");
    String check = System.getenv("LAB_CHECK");
    if (check != null) {
      ModernCheck.run(Path.of(check));
      return;
    }
    System.out.println(
        "Java "
            + Runtime.version()
            + ", Spring Boot "
            + org.springframework.boot.SpringBootVersion.getVersion()
            + ", load average "
            + ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
    System.out.printf(
        "%d searches/s, suppliers answer in %d ms, 48 slots, read timeout 2 s, one retry, 3.5 s for"
            + " the group. The fault hits beta for %d ms.%n",
        Episode.RATE, Supplier.NORMAL, FAULT);
    System.out.printf(
        "theory: beta stuck, a search costs 2 + 2 x 0.05 = 2.1 slot seconds, 48 shared slots carry"
            + " %.0f searches/s; 16 slots carry %d calls/s that take 2 s, %d that take 50 ms, %d"
            + " that take 500 ms%n",
        48 / 2.1, 16 / 2, 16 * 20, 16 * 2);
    System.out.printf(
        "theory with the group timeout: a call to beta that waited w holds its slot for at most 3.5"
            + " - w. At %d searches/s the wait stops growing when 48 / %d = 3.5 - w + 2 x 0.05, at"
            + " w = %.1f s%n",
        Episode.RATE, Episode.RATE, 3.6 - 48.0 / Episode.RATE);
    System.out.println(
        "theory: open connections silent, one failure of 2 s for each; reset, one failure for each"
            + " with POST, half as many with GET, which is sent twice; 503, two requests for one;");
    System.out.printf(
        "        beta healthy but 500 ms, %.0f of 48 shared slots are used, 16 slots carry 32 of %d"
            + " calls/s%n%n",
        Episode.RATE * 0.6, Episode.RATE);
    long start = System.nanoTime();
    var results = measure();
    report(results);
    long wall = System.nanoTime() - start;
    System.out.printf(
        "%nwall %d s, %.1f%% of all CPU cores used by the services, load average %.2f%n",
        wall / 1_000_000_000,
        100.0 * cpuMs * 1_000_000 / wall / Runtime.getRuntime().availableProcessors(),
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
    Single.run();
  }

  static final Map<String, List<List<Episode.Seen>>> bursts = new ConcurrentSkipListMap<>();
  static long cpuMs;

  static Map<String, List<Episode.Result>> measure() throws Exception {
    var results = new ConcurrentHashMap<String, List<Episode.Result>>();
    var cells = new LinkedHashMap<Case, Cell>();
    try (var executor =
        System.getenv("LAB_SERIAL") != null
            ? Executors.newSingleThreadExecutor()
            : Executors.newCachedThreadPool()) {
      for (var c : CASES) cells.put(c, new Cell(c.variant));
      all(
          executor,
          cells.values(),
          cell -> {
            cell.service.ready();
            for (int i = 0; i < 20; i++) Episode.burst(cell.service, 10);
          }); // warm up
      for (int round = 0; round < ROUNDS; round++) {
        boolean look = round == 0;
        all(
            executor,
            CASES,
            c -> {
              var cell = cells.get(c);
              results
                  .computeIfAbsent(c.id(), _ -> new ArrayList<>())
                  .add(
                      Episode.run(
                          cell.service,
                          cell.suppliers,
                          c.burst,
                          () -> c.fault.start(cell.suppliers),
                          c.during,
                          c.after,
                          look));
            });
      }
      for (int round = 0; round < ROUNDS; round++)
        for (boolean stuck : List.of(true, false))
          all(
              executor,
              CASES.stream()
                  .filter(c ->
                      c.fault == LATE
                          && List.of("shared", "split", "split+wait").contains(c.variant))
                  .toList(),
              c -> {
                var cell = cells.get(c);
                if (stuck) LATE.start(cell.suppliers);
                bursts
                    .computeIfAbsent(
                        c.variant + (stuck ? ", beta stuck" : ", all healthy"),
                        _ -> new ArrayList<>())
                    .add(Episode.burst(cell.service, BURST));
                for (var s : cell.suppliers) s.heal();
              });
      for (var cell : cells.values()) cpuMs += Long.parseLong(cell.service.get("/cpu").body());
    } finally {
      for (var cell : cells.values()) cell.close();
    }
    return results;
  }

  /** One service and its three suppliers. */
  record Cell(Supplier[] suppliers, Proc service) {
    Cell(String variant) throws Exception {
      this(variant, new Supplier[] {new Supplier(), new Supplier(), new Supplier()});
    }

    private Cell(String variant, Supplier[] suppliers) throws Exception {
      var v = VARIANTS.get(variant);
      this(suppliers, start(suppliers, v[0], List.of(), Arrays.copyOfRange(v, 1, v.length)));
    }

    void close() throws Exception {
      service.close();
      for (var s : suppliers) s.close();
    }
  }

  interface Action<T> {
    void run(T on) throws Exception;
  }

  static <T> void all(ExecutorService executor, Collection<T> of, Action<T> action)
      throws Exception {
    for (var f :
        executor.invokeAll(
            of.stream()
                .map(x ->
                    (Callable<Void>)
                        () -> {
                          action.run(x);
                          return null;
                        })
                .toList())) f.get();
  }

  static Proc start(Supplier[] s, String client, List<String> jvm, String... args)
      throws Exception {
    return Proc.service(jvm, url(s[0].port()), url(s[1].port()), url(s[2].port()), client, args);
  }

  static String url(int port) {
    return "http://127.0.0.1:" + port;
  }

  static void report(Map<String, List<Episode.Result>> results) {
    for (var c : CASES) {
      var rounds = results.get(c.id());
      var p =
          switch (c.name) {
            case "headers late" ->
                switch (c.variant) {
                  case "shared" -> "P1";
                  case "split" -> "P7";
                  case "apache" -> "P9";
                  default -> "  ";
                };
            case "body in drips" -> "P2";
            case "open connections silent" -> "P3";
            case "open connections reset" -> "P4";
            case "503 at once" -> "P6";
            default -> "P8";
          };
      System.out.println(
          "-- "
              + p
              + " "
              + c.variant
              + (switch (c.variant) {
                case "shared" -> " 48";
                case "split" -> " 3 x 16";
                case "apache" -> ", 48 shared, default pool";
                default -> ", at most 300 ms for a slot";
              })
              + ": beta "
              + c.name);
      for (int i = 0; i < rounds.size(); i++) {
        var r = rounds.get(i);
        System.out.printf(
            "   round %d: of %d searches %d with 503; slowest %d ms, median %d ms, alpha alone %d"
                + " ms; OK during the fault: alpha %.0f%% beta %.0f%% gamma %.0f%%; alpha+gamma OK:"
                + " %s%n",
            i + 1,
            r.all().size(),
            r.rejected(),
            r.max(),
            r.median(),
            r.median("alpha"),
            ok(r, "alpha"),
            ok(r, "beta"),
            ok(r, "gamma"),
            c.during < 4500
                ? "%.0f%%".formatted(others(r.hit()))
                : "%.0f%% of those whose 3.5 s passed inside the fault, %.0f%% of those who arrived in its last second"
                    .formatted(others(r.whole()), others(r.last())));
        System.out.printf(
            "            requests per search: alpha %.2f beta %.2f gamma %.2f; beta still works on"
                + " %d, %d of them for nobody; %s%n",
            r.requests(0), r.requests(1), r.requests(2), r.working(), r.abandoned(), outcome(c, r));
      }
      var first = rounds.getFirst();
      System.out.println("   seen from outside, round 1:");
      if (!first.slots().isEmpty())
        System.out.println(
            "      slots   " + first.slots() + (c.variant.equals("split") ? " (beta's own)" : ""));
      System.out.println("      threads " + first.threads());
      first
          .signals()
          .lines()
          .filter(l ->
              !l.contains("exception=none")
                  || l.contains("/beta")
                  || l.contains("/alpha")
                  || c.name.contains("reset"))
          .forEach(l -> System.out.println("      " + l));
    }
    System.out.println("\n-- compared, all rounds");
    var shared = results.get("shared, headers late");
    compare(
        "P2 slowest search, headers late / body in drips, ms",
        shared,
        results.get("shared, body in drips"),
        Episode.Result::max);
    compare(
        "P2 alpha+gamma OK inside the fault, late / drips, %",
        shared, results.get("shared, body in drips"), r -> others(r.whole()));
    compare(
        "P9 alpha+gamma OK during the fault, shared / apache, %",
        shared, results.get("apache, headers late"), r -> others(r.hit()));
    for (var pair : List.of("shared/split", "shared/shared+wait", "split/split+wait")) {
      shared = results.get(pair.split("/")[0] + ", headers late");
      var other = pair.split("/")[1];
      var o = results.get(other + ", headers late");
      var p = pair.equals("shared/split") ? "P7 " : "   ";
      compare(
          p + "alpha+gamma OK inside the fault, " + pair + ", %",
          shared,
          o,
          r -> others(r.whole()));
      compare(p + "alpha alone, median, " + pair + ", ms", shared, o, r -> r.median("alpha"));
      compare(p + "slowest search, " + pair + ", ms", shared, o, Episode.Result::max);
      compare(p + "median during the fault, " + pair + ", ms", shared, o, Episode.Result::median);
      compare(
          p + "beta works on this many for nobody, " + pair, shared, o, Episode.Result::abandoned);
      compare(
          p + "recovery after the fault, " + pair + ", ms", shared, o, Episode.Result::recovery);
    }
    System.out.printf("%n-- %d searches in the same moment%n", BURST);
    System.out.println(
        "theory, 48 shared, beta stuck: every 2 s 48 more calls to beta get a slot, the others go"
            + " out in between, so about 96 searches get through before 3.5 s are over; 3 x 16: "
            + BURST
            + " / 16 x 50 ms = 0.6 s");
    bursts.forEach((name, rounds) -> {
      for (var r : rounds)
        System.out.printf(
            "   %-26s alpha OK %3d, beta OK %3d, gamma OK %3d; slowest %d ms%n",
            name,
            r.stream().filter(s -> s.ok("alpha")).count(),
            r.stream().filter(s -> s.ok("beta")).count(),
            r.stream().filter(s -> s.ok("gamma")).count(),
            r.stream().mapToLong(Episode.Seen::ms).max().orElseThrow());
    });
    System.out.println();
    var healthy = results.get("shared, healthy, 500 ms");
    var split = results.get("split, healthy, 500 ms");
    compare(
        "P8 beta healthy but 500 ms: beta OK, shared / split, %",
        healthy, split, r -> ok(r, "beta"));
    compare(
        "P8 beta healthy but 500 ms: median, shared / split, ms",
        healthy,
        split,
        Episode.Result::median);
    compare(
        "P8 beta healthy but 500 ms: slowest, shared / split, ms",
        healthy,
        split,
        Episode.Result::max);
  }

  static String outcome(Case c, Episode.Result r) {
    var failed = new TreeMap<String, Long>();
    for (var n : List.of("beta", "gamma"))
      failed.put(n, r.all().stream().filter(s -> s.status() == 200 && !s.ok(n)).count());
    return switch (c.name) {
      case "open connections silent" ->
          r.broken()
              + " open connections went silent, failed calls to beta: "
              + failed.get("beta")
              + ", last one arrived after "
              + lastBroken(r)
              + " ms";
      case "open connections reset" ->
          "connections to be reset: beta "
              + r.broken() / 1000
              + ", gamma "
              + r.broken() % 1000
              + "; failed: "
              + failed;
      case "headers late", "body in drips", "503 at once" ->
          "failed "
              + failed
              + ", recovered "
              + (r.recovery() < 0
                  ? "not within " + c.after + " ms"
                  : r.recovery() + " ms after the fault");
      default -> "failed " + failed;
    };
  }

  static long lastBroken(Episode.Result r) {
    return r.all().stream().filter(s -> !s.complete()).mapToLong(Episode.Seen::at).max().orElse(-1);
  }

  static double ok(Episode.Result r, String name) {
    return Episode.Result.percent(r.hit(), s -> s.ok(name));
  }

  static double others(List<Episode.Seen> of) {
    return Episode.Result.percent(of, s -> s.ok("alpha") && s.ok("gamma"));
  }

  static void compare(
      String what,
      List<Episode.Result> a,
      List<Episode.Result> b,
      ToDoubleFunction<Episode.Result> of) {
    var x = a.stream().mapToDouble(of).toArray();
    var y = b.stream().mapToDouble(of).toArray();
    boolean apart =
        Arrays.stream(x).max().orElseThrow() < Arrays.stream(y).min().orElseThrow()
            || Arrays.stream(y).max().orElseThrow() < Arrays.stream(x).min().orElseThrow();
    System.out.printf(
        "%-75s %12s | %-12s %s%n",
        what,
        Episode.range(x, "%.0f"),
        Episode.range(y, "%.0f"),
        ROUNDS == 1 ? "one round, no verdict" : apart ? "ranges apart" : "no difference");
  }
}
