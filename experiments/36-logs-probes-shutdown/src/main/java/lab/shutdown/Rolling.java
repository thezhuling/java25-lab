package lab.shutdown;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Restarts two services one after the other under a constant load and counts what fails. Several
 * upstream groups, called lanes, point at the same two services, so one restart compares them all.
 */
class Rolling {
  static final int SHORT_MS = 400, LONG_MS = 1500, SHORT_RATE = 50, LONG_RATE = 20;
  // a service that failed gets one trial request after 1 to 2 s, and has to answer that one first
  static final int SETTLE_MS = 2500;

  /** One lane: what is different in Nginx, and its load. */
  record Lane(String name, String server, String upstream, String location, int rate, int ms) {
    /** Leads to the two extra services with the short grace period. */
    boolean shortGrace() {
      return name.equals("long-grace700");
    }
  }

  /**
   * The long lanes never mark a service as failed: the trial request alone would take 1.5 s, and
   * the second stop would come before the first service is trusted again.
   */
  static final List<Lane> LANES =
      List.of(
          new Lane("base", "fail_timeout=1s", "", "", SHORT_RATE, SHORT_MS),
          new Lane(
              "no-retry", "fail_timeout=1s", "", "proxy_next_upstream off;", SHORT_RATE, SHORT_MS),
          new Lane("no-keepalive", "fail_timeout=1s", "keepalive 0;", "", SHORT_RATE, SHORT_MS),
          new Lane("fail10s", "", "", "", SHORT_RATE, SHORT_MS),
          new Lane("long", "max_fails=0", "", "", LONG_RATE, LONG_MS),
          new Lane("long-no-keep", "max_fails=0", "keepalive 0;", "", LONG_RATE, LONG_MS),
          new Lane("long-grace700", "max_fails=0", "", "", LONG_RATE, LONG_MS));

  record Variant(String name, boolean drain, String... args) {
    List<Lane> lanes() {
      return LANES.stream()
          .filter(l -> !l.name.startsWith("long-") || name.equals("default"))
          .toList();
    }
  }

  static final List<Variant> VARIANTS =
      List.of(
          new Variant("immediate", false, "--server.shutdown=immediate"),
          new Variant("default", false),
          new Variant("drain-first", true));

  /** Two more services, restarted together with those of "default". Only one lane leads to them. */
  static final Variant SHORT_GRACE =
      new Variant("", false, "--spring.lifecycle.timeout-per-shutdown-phase=700ms");

  /**
   * @param restart when the answer came: 0 before anything was stopped, then 1 or 2
   */
  record Result(String lane, String method, int restart, Http.Answer answer, long at, long ms) {}

  /**
   * What Nginx writes to its error log: refused, closed after the request was sent, nobody left.
   */
  static final List<String> REASONS =
      List.of(
          "Connection refused",
          "prematurely closed",
          "Connection reset by peer",
          "no live upstreams",
          "timed out");

  /** What one lane saw in one round. */
  static class Tally {
    final int[] get = new int[3], post = new int[3]; // failures by restart
    final Map<String, Integer> sent = new TreeMap<>(), started = new TreeMap<>();
    int rescuedGet, rescuedPost;
    long slowest;
    final Map<String, Integer> failures = new TreeMap<>(), reasons = new TreeMap<>();
  }

  static String http(Variant v, String downed) {
    var s = new StringBuilder();
    for (var l : v.lanes()) {
      int port = Child.FIRST_PORT + (l.shortGrace() ? VARIANTS.size() : VARIANTS.indexOf(v));
      s.append(
          "  upstream %s { server %s:%d %s%s; server %s:%d %s%s; %s }%n"
              .formatted(
                  l.name,
                  Cluster.A,
                  port,
                  l.server,
                  downed.equals(Cluster.A) ? " down" : "",
                  Cluster.B,
                  port,
                  l.server,
                  downed.equals(Cluster.B) ? " down" : "",
                  l.upstream));
    }
    s.append("  server {\n    listen 80 backlog=1024;\n    include /lab/version;\n");
    for (var l : v.lanes())
      s.append(
          "    location /%s/ { proxy_pass http://%s/; %s }%n"
              .formatted(l.name, l.name, l.location));
    return s.append("  }\n").toString();
  }

  static void run(int rounds) throws Exception {
    double half = SHORT_RATE / 2.0;
    System.out.println("== 1. Rolling restart, two services behind Nginx ==");
    System.out.printf(
        "theory, per service: %.0f/s x %.1f s = %.0f short requests running per lane, half of them"
            + " POST%n",
        half, SHORT_MS / 1000.0, half * SHORT_MS / 1000);
    System.out.printf(
        "theory, per service: %.0f/s x %.1f s = %.0f long requests running, after a grace period of"
            + " 0.7 s %.0f are left%n",
        LONG_RATE / 2.0,
        LONG_MS / 1000.0,
        LONG_RATE / 2.0 * LONG_MS / 1000,
        LONG_RATE / 2.0 * (LONG_MS / 1000.0 - 0.7));
    System.out.println(
        "plan: "
            + VARIANTS.size()
            + " variants x "
            + rounds
            + " rounds, each restarts both services once; "
            + LANES.size()
            + " lanes at the same time, the long-* ones only in the variant default\n");

    var all = new TreeMap<String, List<Tally>>(); // "variant/lane"
    try (var nginx = new Cluster(Child.jar(), "  server { listen 80; include /lab/version; }")) {
      for (int round = 1; round <= rounds; round++) {
        // all services of a round start together, that saves half of the time
        var services = new ArrayList<Service>();
        try {
          for (int i = 0; i <= VARIANTS.size(); i++)
            for (var machine : List.of(Cluster.A, Cluster.B))
              services.add(new Service(nginx, machine, i));
          for (var s : services) s.child.ready();
          var order = new ArrayList<Integer>();
          for (int i = 0; i < VARIANTS.size(); i++) order.add(i);
          Collections.rotate(order, round - 1);
          for (int i : order) {
            var pairs = new ArrayList<>(services.subList(2 * i, 2 * i + 2));
            if (VARIANTS.get(i).name.equals("default"))
              pairs.addAll(services.subList(2 * VARIANTS.size(), services.size()));
            var tallies = roll(nginx, VARIANTS.get(i), round, pairs);
            tallies.forEach((lane, t) ->
                all.computeIfAbsent(VARIANTS.get(i).name + "/" + lane, _ -> new ArrayList<Tally>())
                    .add(t));
          }
        } finally {
          for (var s : services) s.child.close();
        }
      }
    }
    summary(all);
  }

  static class Service {
    final Cluster cluster;
    final String machine;
    final int inside;
    final Variant variant;
    Child child;

    Service(Cluster cluster, String machine, int variant) throws Exception {
      this.cluster = cluster;
      this.machine = machine;
      this.inside = Child.FIRST_PORT + variant;
      this.variant = variant < VARIANTS.size() ? VARIANTS.get(variant) : SHORT_GRACE;
      start();
    }

    Service start() throws Exception {
      child = new Child(cluster, machine, inside, Child.JVM, Child.appArgs(variant.args));
      return this;
    }
  }

  /**
   * @param services a, b, and maybe two more that are stopped at the same moments
   */
  static Map<String, Tally> roll(Cluster nginx, Variant v, int round, List<Service> services)
      throws Exception {
    nginx.reload(http(v, ""));
    int logged = nginx.access().size(), errors = nginx.errors().size();
    var results = new ConcurrentLinkedQueue<Result>();
    var seenByServices = new ArrayList<Child.Line>();
    var load = new Load(nginx.port, v.lanes(), results, round * 31L + v.name.hashCode());
    Thread.sleep(LONG_MS + 200);

    var exits = new ArrayList<Long>();
    var downs = new ArrayList<Long>();
    for (var machine : List.of(Cluster.A, Cluster.B)) {
      if (v.drain) {
        nginx.reload(http(v, machine));
        Thread.sleep(500);
      }
      load.restart++;
      downs.add(System.nanoTime());
      try (var together = Executors.newVirtualThreadPerTaskExecutor()) {
        var restarts = new ArrayList<Future<Long>>();
        for (var s : services)
          if (s.machine.equals(machine))
            restarts.add(
                together.submit(() -> {
                  long ms = s.child.stop();
                  synchronized (seenByServices) {
                    seenByServices.addAll(s.child.out);
                  }
                  s.start().child.ready();
                  return ms;
                }));
        exits.add(restarts.getFirst().get());
        for (var r : restarts) r.get();
      }
      if (v.drain) nginx.reload(http(v, ""));
      if (machine.equals(Cluster.A)) Thread.sleep(SETTLE_MS);
    }
    // until fail_timeout=10s is over as well
    long rest =
        v.name.equals("default") ? 11_500 - (System.nanoTime() - downs.get(0)) / 1_000_000 : 0;
    Thread.sleep(Math.max(200, rest));
    load.finish();
    for (var s : services) {
      seenByServices.addAll(s.child.out);
      s.child.close();
    }

    var tallies = new TreeMap<String, Tally>();
    for (var l : v.lanes()) tallies.put(l.name, new Tally());
    for (var r : results) {
      var t = tallies.get(r.lane);
      t.sent.merge(r.method, 1, Integer::sum);
      if (r.answer.status() == 200) {
        t.slowest = Math.max(t.slowest, r.ms);
        continue;
      }
      (r.method.equals("GET") ? t.get : t.post)[r.restart]++;
      t.failures.merge(r.answer.toString(), 1, Integer::sum);
    }
    for (var line : seenByServices) {
      var w = line.text().split(" ");
      if (w[0].equals("W")) tallies.get(w[1]).started.merge(w[2], 1, Integer::sum);
    }
    // more than one upstream address and still a 200: the retry of Nginx has saved this one
    var lines = nginx.access();
    for (var line : lines.subList(logged, lines.size())) {
      var f = line.split("\\|");
      if (f.length < 5 || f[0].equals("-") || !f[2].equals("200") || !f[3].contains(",")) continue;
      if (f[1].equals("GET")) tallies.get(f[0]).rescuedGet++;
      else tallies.get(f[0]).rescuedPost++;
    }
    var log = nginx.errors();
    for (var line : log.subList(errors, log.size()))
      for (var reason : REASONS)
        for (var l : v.lanes())
          if (line.contains(reason) && line.contains("&r=" + l.name + " "))
            tallies.get(l.name).reasons.merge(reason, 1, Integer::sum);

    System.out.printf(
        "round %d  %-12s stopping took %d and %d ms, second stop %.1f s after the first%n",
        round, v.name, exits.get(0), exits.get(1), (downs.get(1) - downs.get(0)) / 1e9);
    System.out.println(
        "    lane            GET failed  POST failed   saved by a retry   runs - requests  slowest 200"
            + "  what nginx saw");
    for (var l : v.lanes()) {
      var t = tallies.get(l.name);
      System.out.printf(
          "    %-15s %3d of %-4d %3d of %-4d   %3d GET %3d POST  %4d GET %4d POST %5d ms   %s %s%n",
          l.name,
          sum(t.get),
          t.sent.get("GET"),
          sum(t.post),
          t.sent.get("POST"),
          t.rescuedGet,
          t.rescuedPost,
          twice(t, "GET"),
          twice(t, "POST"),
          t.slowest,
          t.reasons,
          t.failures.keySet().equals(java.util.Set.of("502")) ? "" : t.failures);
    }
    if (v.name.equals("default")) {
      double left = 10 - (downs.get(1) - downs.get(0)) / 1e9;
      System.out.printf(
          "    theory for fail10s: the first service is still avoided for %.1f to %.1f s after the"
              + " second stop, x %d/s = %.0f to %.0f failures%n",
          left, left + 1, SHORT_RATE, left * SHORT_RATE, (left + 1) * SHORT_RATE);
    }
    return tallies;
  }

  static int twice(Tally t, String method) {
    return t.started.getOrDefault(method, 0) - t.sent.get(method);
  }

  static int sum(int[] n) {
    return n[0] + n[1] + n[2];
  }

  static void summary(Map<String, List<Tally>> all) {
    System.out.println(
        "\nfailures per restart, first+second, one pair per round (before the first stop: must be"
            + " 0)");
    System.out.printf("    %-32s %-28s %-28s %s%n", "variant/lane", "GET", "POST", "before");
    for (var v : VARIANTS)
      for (var l : v.lanes()) {
        var tallies = all.get(v.name + "/" + l.name);
        var get = new StringBuilder();
        var post = new StringBuilder();
        int before = 0;
        for (var t : tallies) {
          get.append(t.get[1]).append('+').append(t.get[2]).append("  ");
          post.append(t.post[1]).append('+').append(t.post[2]).append("  ");
          before += t.get[0] + t.post[0];
        }
        System.out.printf("    %-32s %-28s %-28s %d%n", v.name + "/" + l.name, get, post, before);
      }
    claim(all, "P1", "immediate", "base", "no-retry");
    claim(all, "P2", "default", "base");
    claim(all, "P3", "default", "no-keepalive", "no-retry");
    claim(all, "P4", "default", "fail10s");
    claim(
        all,
        "P5",
        "drain-first",
        VARIANTS.getLast().lanes().stream().map(Lane::name).toArray(String[]::new));
    claim(all, "P6", "default", "long", "long-no-keep", "long-grace700");
    System.out.println("\nPOST failures per stop, lowest to highest of the rounds");
    compare(all, "P1", "immediate/base", "default/base");
    compare(all, "P3", "default/base", "default/no-keepalive");
    compare(all, "P3", "default/long", "default/long-no-keep");
    compare(all, "P5", "default/base", "drain-first/base");
    compare(all, "P5", "default/long", "drain-first/long");
    compare(all, "P6", "default/long", "default/long-grace700");
  }

  /**
   * The first and the second stop are compared separately, they are not alike: only at the second
   * one Nginx has many idle connections, left over from the time when one service did all the work.
   */
  static void compare(Map<String, List<Tally>> all, String p, String a, String b) {
    var line = new StringBuilder("%s %-15s vs %-22s".formatted(p, a, b));
    for (int stop = 1; stop <= 2; stop++) {
      var x = failures(all.get(a), stop);
      var y = failures(all.get(b), stop);
      boolean apart = x.getMax() < y.getMin() || y.getMax() < x.getMin();
      line.append(
          "  stop %d: %d to %d vs %d to %d, %s"
              .formatted(
                  stop,
                  x.getMin(),
                  x.getMax(),
                  y.getMin(),
                  y.getMax(),
                  apart ? "different" : "no difference"));
    }
    System.out.println(line);
  }

  static java.util.IntSummaryStatistics failures(List<Tally> tallies, int stop) {
    return tallies.stream().mapToInt(t -> t.post[stop]).summaryStatistics();
  }

  static void claim(Map<String, List<Tally>> all, String p, String variant, String... lanes) {
    for (var lane : lanes) {
      int get = 0, post = 0, saved = 0, twice = 0;
      for (var t : all.get(variant + "/" + lane)) {
        get += sum(t.get);
        post += sum(t.post);
        saved += t.rescuedGet + t.rescuedPost;
        twice += twice(t, "GET");
      }
      System.out.printf(
          "%s %-12s %-18s failed: %d GET, %d POST; saved by a retry: %d; GET runs - requests: %d%n",
          p, variant, lane, get, post, saved, twice);
    }
  }

  /** Requests leave on schedule, whether or not the earlier ones are back. */
  static class Load {
    volatile int restart;
    private volatile boolean stopped;
    private final java.util.concurrent.ExecutorService threads =
        Executors.newVirtualThreadPerTaskExecutor();

    Load(int port, List<Lane> lanes, ConcurrentLinkedQueue<Result> results, long seed) {
      for (var l : lanes) {
        var random = new Random(seed + l.name.hashCode());
        threads.submit(
            (Callable<Void>)
                () -> {
                  long gap = 1_000_000_000L / l.rate, start = System.nanoTime();
                  for (long i = 0; !stopped; i++) {
                    // a random moment in every slot and a random method, or each service would get
                    // only GETs or only POSTs
                    long due = start + i * gap + (long) (random.nextDouble() * gap);
                    var method = random.nextBoolean() ? "GET" : "POST";
                    long wait = due - System.nanoTime();
                    if (wait > 0) Thread.sleep(java.time.Duration.ofNanos(wait));
                    threads.submit(() -> {
                      long t = System.nanoTime();
                      var answer =
                          Http.send(
                              port,
                              method,
                              "/" + l.name + "/work?ms=" + l.ms + "&r=" + l.name,
                              "",
                              method.equals("POST") ? "x" : "");
                      results.add(
                          new Result(
                              l.name,
                              method,
                              restart,
                              answer,
                              t,
                              (System.nanoTime() - t) / 1_000_000));
                    });
                  }
                  return null;
                });
      }
    }

    void finish() throws InterruptedException {
      stopped = true;
      Thread.sleep(100); // the last ones are on their way
      threads.close();
    }
  }
}
