import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/// Closed-loop load on two targets, called by bin/bench:
///
/// ```
/// java Load.java baseA baseB path body concurrency requestsPerRound warmupRequests rounds
/// ```
public class Load {
  record Round(double rps, double p50, double p99, int failed) {}

  public static void main(String[] a) throws Exception {
    String[] base = {a[0], a[1]};
    int conc = Integer.parseInt(a[4]),
        n = Integer.parseInt(a[5]),
        warm = Integer.parseInt(a[6]),
        rounds = Integer.parseInt(a[7]);
    var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    for (int left = warm; left > 0; left -= n)
      for (var b : base) run(client, b + a[2], a[3], conc, Math.min(left, n));
    var got = List.of(new ArrayList<Round>(), new ArrayList<Round>());
    for (int r = 0; r < rounds; r++) {
      // A B, B A, A B ... so slow drift of the machine hits both sides
      for (int k = 0; k < 2; k++) {
        int t = (r + k) % 2;
        got.get(t).add(run(client, base[t] + a[2], a[3], conc, n));
      }
    }
    System.out.printf(
        "%-10s %34s %34s   %s%n", "", "A  median (min - max)", "B  median (min - max)", "verdict");
    for (var metric : List.of("rps", "p50 ms", "p99 ms")) {
      double[] x = column(got.get(0), metric), y = column(got.get(1), metric);
      boolean overlap = x[0] <= y[x.length - 1] && y[0] <= x[x.length - 1];
      double mx = x[x.length / 2], my = y[y.length / 2];
      System.out.printf(
          "%-10s %34s %34s   %s%n",
          metric,
          show(x),
          show(y),
          overlap ? "ranges overlap: no difference" : "B %+.0f%%".formatted((my / mx - 1) * 100));
    }
    for (int t = 0; t < 2; t++)
      System.out.printf(
          "failed %s: %d of %d%n",
          "AB".charAt(t), got.get(t).stream().mapToInt(Round::failed).sum(), n * rounds);
  }

  static double[] column(List<Round> l, String m) {
    return l.stream()
        .mapToDouble(r ->
            switch (m) {
              case "rps" -> r.rps;
              case "p50 ms" -> r.p50;
              default -> r.p99;
            })
        .sorted()
        .toArray();
  }

  static String show(double[] v) {
    return "%.1f (%.1f - %.1f)".formatted(v[v.length / 2], v[0], v[v.length - 1]);
  }

  static Round run(HttpClient c, String url, String body, int conc, int n) throws Exception {
    var b = HttpRequest.newBuilder(URI.create(url)).timeout(java.time.Duration.ofSeconds(30));
    var req =
        body.isEmpty()
            ? b.build()
            : b.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    var next = new AtomicInteger();
    var failed = new AtomicInteger();
    var ns = new long[n];
    long t0 = System.nanoTime();
    try (var ex = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int w = 0; w < conc; w++)
        ex.submit(() -> {
          for (int i; (i = next.getAndIncrement()) < n; ) {
            long t = System.nanoTime();
            try {
              if (c.send(req, HttpResponse.BodyHandlers.discarding()).statusCode() != 200)
                failed.incrementAndGet();
            } catch (Exception e) {
              failed.incrementAndGet();
            }
            ns[i] = System.nanoTime() - t;
          }
        });
    }
    double sec = (System.nanoTime() - t0) / 1e9;
    Arrays.sort(ns);
    return new Round(
        n / sec,
        ns[n / 2] / 1e6,
        ns[(int) Math.min(n - 1, Math.ceil(n * .99) - 1)] / 1e6,
        failed.get());
  }
}
