package lab.http3;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lab.http3.exercise.Http3Caller.Strategy;

/// Runs in the JDK container, started by `Main`. The rows of parts 2 and 3 run at the same time:
/// they spend nearly all of it waiting, and every row has its own client.
public class Inside {
  static final int PASS = 8443;
  static final int DROP = 8444;
  static final int DROP_NO_ALT_SVC = 8445;
  static final int SWITCHED = 8446;
  static final List<Integer> PORTS = List.of(PASS, DROP, DROP_NO_ALT_SVC, SWITCHED);

  /// Plain HTTP behind `/slow`, only for the check of the exercise.
  static final int SLOW = 9100;

  /// Accepts TCP connections and never says a word, only for the check of the exercise.
  static final int SILENT = 9101;

  private static final Duration LONG = Duration.ofSeconds(45);
  private static final Duration SHORT = Duration.ofSeconds(8);
  private static final Duration SECOND = Duration.ofSeconds(1);
  private static final int MANY = 45;

  public static void main(String[] args) throws Exception {
    if (args.length == 1 && args[0].equals("short-handshake")) {
      System.out.print(row("", Strategy.REQUEST, DROP, SHORT, null, false, 3, 0));
      System.exit(0);
    }
    var pass = new UdpGate(PASS, true);
    new UdpGate(DROP, false);
    new UdpGate(DROP_NO_ALT_SVC, false);
    var switched = new UdpGate(SWITCHED, false);
    warmUp();
    boolean ok = true;
    if (args.length == 1 && args[0].equals("check")) ok = ExerciseCheck.run(switched);
    else lab(pass);
    System.exit(ok ? 0 : 1);
  }

  private static void lab(UdpGate pass) throws Exception {
    System.out.println("JDK " + Runtime.version() + ", " + System.getProperty("os.name"));
    System.out.println("\n== P1 UDP works: which protocol did each request use?");
    for (int round = 1; round <= 3; round++)
      for (var s : Strategy.values())
        System.out.print(row("round " + round, s, PASS, SHORT, null, false, 3, 0));

    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var blocked = new ArrayList<Future<String>>();
      for (var s : List.of(Strategy.REQUEST, Strategy.CLIENT, Strategy.ALT_SVC))
        blocked.add(pool.submit(() -> row("limit 45 s", s, DROP, LONG, null, false, 3, 0)));
      blocked.add(
          pool.submit(() -> row("limit 45 s", Strategy.H3_ONLY, DROP, LONG, null, false, 1, 0)));
      for (var s : List.of(Strategy.REQUEST, Strategy.CLIENT, Strategy.ALT_SVC))
        blocked.add(pool.submit(() -> row("limit 8 s", s, DROP, SHORT, null, false, 7, 0)));
      blocked.add(
          pool.submit(
              () -> row("P5 3 s apart", Strategy.CLIENT, DROP, LONG, null, false, 3, 3000)));

      var causes = new ArrayList<Future<String>>();
      for (var s : List.of(Strategy.REQUEST, Strategy.ALT_SVC)) {
        causes.add(
            pool.submit(() -> row("no Alt-Svc", s, DROP_NO_ALT_SVC, SHORT, null, false, 3, 0)));
        causes.add(pool.submit(() -> row("connect 1 s", s, DROP, SHORT, SECOND, false, MANY, 0)));
        causes.add(pool.submit(() -> row("+ send again", s, DROP, SHORT, SECOND, true, 6, 0)));
      }
      causes.add(pool.submit(shortHandshake()));

      var optional =
          System.getenv("LAB_OPTIONAL") == null ? null : pool.submit(() -> rebinding(pass));

      System.out.println("\n== P2 UDP is swallowed: does the client fall back?");
      for (var f : blocked) System.out.print(f.get());
      System.out.println("\n== P3 UDP is swallowed: why is the second request worse?");
      for (var f : causes) System.out.print(f.get());
      if (optional != null) {
        System.out.println("\n== P4 optional: the source port changes under a live connection");
        System.out.print(optional.get());
      }
    }
  }

  /// The limit of the handshake is a system property, read once per JVM. It is not documented, and
  /// it is used here only to show the cause.
  private static Callable<String> shortHandshake() {
    return () -> {
      var process =
          new ProcessBuilder(
                  "java",
                  "-Djdk.httpclient.quic.maxInitialTimeout=2",
                  "-cp",
                  "/lab.jar",
                  "lab.http3.Inside",
                  "short-handshake")
              .redirectError(ProcessBuilder.Redirect.INHERIT)
              .start();
      return new String(process.getInputStream().readAllBytes())
          .replaceFirst("^ {13}", "%-13s".formatted("handshake 2 s"));
    };
  }

  private static String rebinding(UdpGate gate) throws Exception {
    var out = new StringBuilder();
    try (var calls = new Calls(Strategy.H3_ONLY, PASS, Duration.ofSeconds(4), SECOND, false)) {
      long start = System.nanoTime();
      for (int i = 1; i <= 24; i++) {
        if (i == 4 || i == 8) {
          gate.rebind();
          out.append("   the source port changes\n");
        }
        var r = calls.get();
        out.append(
            "   at %5.1f s  #%-2d %5d ms  %s%n"
                .formatted(Calls.millis(start) / 1000.0, i, r.millis(), r.text()));
        Thread.sleep(500);
      }
    }
    return out.toString();
  }

  /// Class loading and the first TLS handshake must not count against the first row.
  private static void warmUp() throws Exception {
    for (int i = 0; i < 50; i++)
      for (var s : List.of(Strategy.H3_ONLY, Strategy.ALT_SVC))
        try (var calls = new Calls(s, PASS, SHORT, SECOND, false)) {
          if (calls.get().version() != null && s == Strategy.ALT_SVC) return;
        }
    throw new IllegalStateException("Nginx does not answer");
  }

  /// A new client sends `count` requests one after the other. Results in a row are folded if they
  /// are equal and took about as long.
  private static String row(
      String label,
      Strategy strategy,
      int port,
      Duration timeout,
      Duration connectTimeout,
      boolean resend,
      int count,
      long pause)
      throws InterruptedException {
    var out = new StringBuilder("%-13s %-8s".formatted(label, strategy));
    try (var calls = new Calls(strategy, port, timeout, connectTimeout, resend)) {
      String last = "";
      long min = 0, max = 0;
      int from = 1;
      for (int i = 1; i <= count + 1; i++) {
        var r = i > count ? null : calls.get();
        var kind = r == null ? null : r.text() + " ~" + Math.round(r.millis() / 1000.0);
        if (i > 1 && !last.equals(kind)) {
          out.append(from > 1 ? "\n" + " ".repeat(22) : "")
              .append(from == i - 1 ? " #" + from : " #" + from + "-" + (i - 1))
              .append(min == max ? " %d ms ".formatted(min) : " %d-%d ms ".formatted(min, max))
              .append(last.replaceFirst(" ~\\d+$", ""));
          from = i;
        }
        if (r == null) break;
        min = from == i ? r.millis() : Math.min(min, r.millis());
        max = from == i ? r.millis() : Math.max(max, r.millis());
        last = kind;
        if (i < count) Thread.sleep(pause);
      }
    }
    return out.append('\n').toString();
  }
}
