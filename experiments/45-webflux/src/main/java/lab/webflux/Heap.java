package lab.webflux;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// How much heap does one waiting request keep alive? Everything runs on WebFlux with the virtual
/// thread switch on and calls the same upstream with the same WebClient. The only difference: the
/// method returns a String and calls `block()`, or it returns the Mono.
///
/// Buffers of Netty outside the heap are not part of the numbers.
class Heap {
  static final String SIZE = System.getenv("LAB_SMALL");
  static final boolean SMALL = SIZE != null;
  static final int REQUESTS = SMALL ? Math.max(200, Integer.parseInt(SIZE)) : 2000;
  static final int ROUNDS = SMALL ? 1 : 3, WAVES = 2;

  static final int FEW = 50;

  /** Bytes. few: a few connections open. idle: all connections open, nobody waits. */
  record Point(long few, long idle, long busy, long stacks) {
    double each() {
      return (busy - idle) / 1024.0 / REQUESTS;
    }

    /** One connection from the client and one to the upstream. */
    double connections() {
      return (idle - few) / 1024.0 / (REQUESTS - FEW);
    }

    double stack() {
      return stacks / 1024.0 / REQUESTS;
    }
  }

  static void run(Upstream upstream) throws Exception {
    Main.title("live heap of %d waiting requests, -Xmx512m".formatted(REQUESTS));
    if (SMALL) System.out.println("LAB_SMALL: only to see that it works, the numbers mean nothing");
    System.out.println(
        "expected: a waiting virtual thread keeps its stack in the heap, some 50 frames of up to"
            + " 100 bytes, so 4 to 10 KB more with block()");
    Map<String, List<Point>> points = new LinkedHashMap<>();
    for (int round = 1; round <= ROUNDS; round++) {
      var order = round % 2 == 1 ? List.of("mono", "string") : List.of("string", "mono");
      for (var variant : order) {
        var measured = measure(upstream, variant);
        points.computeIfAbsent(variant, _ -> new ArrayList<>()).addAll(measured);
        for (var p : measured)
          System.out.printf(
              "P9 round %d %-6s idle %5.1f MB, waiting %6.1f MB: %5.1f KB per waiting request, of it"
                  + " stacks of virtual threads %4.1f KB; its two open connections %4.1f KB%n",
              round, variant, mb(p.idle), mb(p.busy), p.each(), p.stack(), p.connections());
      }
    }
    var mono = points.get("mono").stream().mapToDouble(Point::each).summaryStatistics();
    var string = points.get("string").stream().mapToDouble(Point::each).summaryStatistics();
    System.out.printf(
        "P9 KB per waiting request: Mono %.1f to %.1f, String with block() %.1f to %.1f%n",
        mono.getMin(), mono.getMax(), string.getMin(), string.getMax());
    if (string.getMin() <= mono.getMax() && mono.getMin() <= string.getMax())
      System.out.println("P9 no difference, the ranges overlap");
    else
      System.out.printf(
          "P9 averages differ by %.1f KB per request, %.0f%% of the one with Mono%n",
          string.getAverage() - mono.getAverage(),
          100 * (string.getAverage() / mono.getAverage() - 1));
  }

  private static double mb(long bytes) {
    return bytes / 1048576.0;
  }

  private static List<Point> measure(Upstream upstream, String variant) throws Exception {
    var points = new ArrayList<Point>();
    var clients = new ArrayList<Socket>();
    // The default pool of 500 connections would make the others wait for a connection.
    try (var app =
        Proc.app(
            upstream.port(),
            "-Xmx512m",
            "-Dreactor.netty.pool.maxConnections=" + (REQUESTS + 100),
            Main.TYPE + "reactive",
            Main.VIRTUAL + "true")) {
      long few = 0;
      for (int i = 0; i < REQUESTS; i++) {
        if (i == FEW) {
          for (int j = 0; j < 20; j++) wave(upstream, variant, clients, null); // warm up
          few = Long.parseLong(app.ask("live"));
        }
        var s = new Socket(InetAddress.getLoopbackAddress(), app.port);
        s.setSoLinger(true, 0); // no TIME_WAIT
        clients.add(s);
      }
      wave(upstream, variant, clients, null); // opens the other connections to the upstream
      for (int i = 0; i < WAVES; i++) {
        long before = few, idle = Long.parseLong(app.ask("live"));
        wave(
            upstream,
            variant,
            clients,
            () ->
                points.add(
                    new Point(
                        before,
                        idle,
                        Long.parseLong(app.ask("live")),
                        Long.parseLong(app.ask("chunks")))));
      }
    } finally {
      for (var s : clients) s.close();
    }
    return points;
  }

  interface Step {
    void run() throws Exception;
  }

  /** All clients ask, the step runs while the upstream holds every one of them, then they go on. */
  private static void wave(Upstream upstream, String variant, List<Socket> clients, Step step)
      throws Exception {
    var request =
        ("GET /held/" + variant + " HTTP/1.1\r\nHost: localhost\r\nAccept: text/plain\r\n\r\n")
            .getBytes();
    for (int i = 0; i < clients.size(); i++) {
      clients.get(i).getOutputStream().write(request);
      if (i % 50 == 49) held(upstream, i + 1); // macOS lets only 128 connects wait
    }
    held(upstream, clients.size());
    if (step != null) step.run();
    if (upstream.holding.get() != clients.size())
      throw new IllegalStateException("somebody left while we were measuring");
    upstream.release();
    for (var s : clients) read(s);
    held(upstream, 0);
  }

  private static void held(Upstream upstream, int wanted) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    while (upstream.holding.get() != wanted) {
      if (System.currentTimeMillis() > end)
        throw new IllegalStateException(upstream.holding + " of " + wanted + " are waiting");
      Thread.sleep(1);
    }
  }

  private static void read(Socket s) throws IOException {
    var in = new BufferedInputStream(s.getInputStream());
    var head = new StringBuilder();
    while (head.indexOf("\r\n\r\n") < 0) {
      int b = in.read();
      if (b < 0) throw new IOException("closed by the service");
      head.append((char) b);
    }
    var text = head.toString();
    if (!text.startsWith("HTTP/1.1 200")) throw new IOException(text);
    in.readNBytes(Integer.parseInt(text.replaceAll("(?si).*content-length: (\\d+).*", "$1")));
  }
}
