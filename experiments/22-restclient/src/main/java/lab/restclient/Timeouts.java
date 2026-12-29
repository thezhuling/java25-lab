package lab.restclient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** One slow phase at a time, against clients that differ in one setting. */
class Timeouts {
  static final int CONNECT = 500, READ = 1000, LEASE = 300;
  static final String C = "--spring.http.clients.connect-timeout=" + CONNECT + "ms",
      R = "--spring.http.clients.read-timeout=" + READ + "ms";

  /** All rounds of one line of the output. */
  record Cell(String what, String theory, List<Long> ms, List<String> outcome) {
    Cell(String what, String theory) {
      this(what, theory, new ArrayList<>(), new ArrayList<>());
    }

    long min() {
      return ms.stream().mapToLong(l -> l).min().orElse(0);
    }

    long max() {
      return ms.stream().mapToLong(l -> l).max().orElse(0);
    }

    void print() {
      System.out.printf(
          "%s%n     theory %s, measured %s ms, range %d-%d%n     %s%n",
          what, theory, ms, min(), max(), String.join(" / ", outcome.stream().distinct().toList()));
    }
  }

  static final Map<String, Cell> cells = new LinkedHashMap<>();

  static void run(boolean small) throws Exception {
    int rounds = small ? 1 : 3;
    try (var peer = new Peer();
        var nobody =
            new Peer(); // the second one only for the calls without a connect timeout, where the
        // kernel decides
        var jdk = caller(false, List.of(), peer, C, R);
        var jdkRead = caller(false, List.of(), peer, R);
        var jdkNone = caller(false, List.of(), peer);
        var apache = caller(true, List.of(), peer, C, R);
        var apacheRead = caller(true, List.of(), peer, R);
        var lease = caller(true, List.of("-Dlab.lease=" + LEASE), peer, C, R)) {
      System.out.printf(
          "connect timeout %d ms, read timeout %d ms unless a line says otherwise; %d round(s)%n",
          CONNECT, READ, rounds);
      String full = "http://127.0.0.1:" + nobody.full.getLocalPort();
      long t0 = System.nanoTime();
      var endless = new LinkedHashMap<String, CompletableFuture<String>>();
      endless.put("P2 Apache, only the read timeout set", later(apacheRead, full, t0));
      endless.put("P2 JDK, no timeout set              ", later(jdkNone, full, t0));

      // the client that waits in the background cannot be asked, so a second one without timeouts
      // does the rest
      try (var jdkNone2 = caller(false, List.of(), peer)) {
        for (int i = 0; i < rounds; i++) {
          full = "http://127.0.0.1:" + peer.full.getLocalPort();
          String tls = "https://127.0.0.1:" + peer.silent.getLocalPort();
          one("P1 JDK, connection not accepted", "500 ms", jdk, full);
          one("P1 Apache, connection not accepted", "500 ms", apache, full);
          one("P1 JDK, connected, TLS handshake not answered", "500 ms", jdk, tls);
          one("P1 Apache, connected, TLS handshake not answered", "500 ms", apache, tls);
          one(
              "P2 JDK, connection not accepted, only the read timeout set",
              "1000 ms",
              jdkRead,
              full);
          one(
              "P3 JDK, answer starts after " + Peer.LATE + " ms",
              "1000 ms",
              jdk,
              peer.url("/late"));
          one(
              "P3 Apache, answer starts after " + Peer.LATE + " ms",
              "1000 ms",
              apache,
              peer.url("/late"));
          one(
              "P3 JDK, answer starts after " + Peer.LATE + " ms, no timeout set",
              "2000 ms",
              jdkNone2,
              peer.url("/late"));
          String drip = ", body in pieces, one every " + Peer.GAP + " ms";
          one("P4 P5 JDK" + drip, "1000 ms", jdk, peer.url("/drip"));
          one("P4 Apache" + drip, "2400 ms", apache, peer.url("/drip"));
          add(
              "P4 JDK client without Spring, HttpRequest.timeout(1 s)" + drip,
              "2400 ms",
              jdk.ask("raw " + peer.url("/drip") + " " + READ));
          wave(
              "P6 JDK, 20 calls at once, each needs " + Peer.HOLD + " ms",
              "all after 500 ms",
              jdk,
              peer);
          wave(
              "P6 Apache, the same",
              "20 / 5 connections x 500 ms = 2000 ms for the last one",
              apache,
              peer);
          wave(
              "P6 Apache, waiting for a connection limited to " + LEASE + " ms",
              "15 fail after 300 ms, 5 succeed after 500 ms",
              lease,
              peer);
        }
      }
      cells.values().forEach(Cell::print);
      compare("P1", "P1 JDK, connection not accepted", "P1 Apache, connection not accepted");
      compare(
          "P3",
          "P3 JDK, answer starts after " + Peer.LATE + " ms",
          "P3 Apache, answer starts after " + Peer.LATE + " ms");

      for (var e : endless.entrySet()) {
        long left = 80_000 - (System.nanoTime() - t0) / 1_000_000;
        String result;
        try {
          result = e.getValue().get(Math.max(1, left), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException x) {
          result = "still waiting after " + (System.nanoTime() - t0) / 1_000_000_000 + " s";
        }
        System.out.println(e.getKey() + ", connection not accepted: " + result);
      }
    }
  }

  static Proc caller(boolean apache, List<String> jvm, Peer peer, String... properties)
      throws Exception {
    var p = new Proc(apache, jvm, Caller.class, properties);
    if (!p.hello.get("factory").startsWith(apache ? "HttpComponents" : "Jdk"))
      throw new IllegalStateException(p.hello.toString());
    for (int i = 0; i < 20; i++) p.ask("get " + peer.url("/ok") + " 5"); // warm up
    return p;
  }

  static CompletableFuture<String> later(Proc p, String url, long t0) {
    return CompletableFuture.supplyAsync(() -> {
      try {
        return p.ask("get " + url + " 1").get("error")
            + ", after "
            + (System.nanoTime() - t0) / 1_000_000
            + " ms";
      } catch (Exception e) {
        return e.toString();
      }
    });
  }

  static void one(String what, String theory, Proc p, String url) throws Exception {
    add(what, theory, p.ask("get " + url + " 1"));
  }

  static void add(String what, String theory, Map<String, String> r) {
    var cell = cells.computeIfAbsent(what, w -> new Cell(w, theory));
    boolean ok = r.get("failed").equals("0");
    cell.ms.add(Long.parseLong(r.get(ok ? "okMax" : "failedMax")));
    cell.outcome.add(ok ? "no error" : r.get("error"));
  }

  static void wave(String what, String theory, Proc p, Peer peer) throws Exception {
    var r = p.ask("get " + peer.url("/hold") + " 20");
    var cell = cells.computeIfAbsent(what, w -> new Cell(w, theory));
    cell.ms.add(Math.max(Long.parseLong(r.get("okMax")), Long.parseLong(r.get("failedMax"))));
    cell.outcome.add(
        r.get("failed").equals("0")
            ? "20 succeed"
            : "%s fail, the last after %s ms, the rest succeeds within %s ms; %s"
                .formatted(r.get("failed"), r.get("failedMax"), r.get("okMax"), r.get("error")));
  }

  static void compare(String id, String one, String two) {
    Cell a = cells.get(one), b = cells.get(two);
    boolean overlap = a.min() <= b.max() && b.min() <= a.max();
    System.out.println(
        id
            + " JDK against Apache: "
            + (a.ms.size() < 2
                ? "one round, nothing to compare"
                : overlap
                    ? "ranges overlap, no difference"
                    : "ranges do not overlap, " + a.ms + " and " + b.ms));
  }
}
