package lab.webflux;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/** The same streaming endpoint on both stacks, and what each knows about a client that left. */
class Streams {
  static void run(Upstream upstream) throws Exception {
    Main.title("one streaming endpoint, two stacks; nothing here is a benchmark");
    int port = upstream.port();
    try (var mvc = Proc.app(port, Main.TYPE + "servlet", Main.VIRTUAL + "true");
        var flux = Proc.app(port, Main.TYPE + "reactive", Main.VIRTUAL + "true")) {
      System.out.println("servlet runs on " + mvc.server + ", reactive on " + flux.server);
      for (var app : new Proc[] {mvc, flux}) // the first call loads classes
      try (var _ = new Sse(app.port, "/first?id=warm&beat=0", true)) {
          Thread.sleep(600);
        }
      Main.together(
          () -> first("P1", "MVC    ", mvc, upstream, "mvc", 0),
          () -> first("P1", "WebFlux", flux, upstream, "flux", 0),
          () -> unread("MVC    ", mvc),
          () -> unread("WebFlux", flux));
      System.out.println();
      var tasks = new ArrayList<Callable<String>>();
      for (int every : new int[] {200, 1000, 2000})
        for (double phase : new double[] {.2, .5, .8})
          tasks.add(() -> beats(mvc, every, phase, true));
      for (int every : new int[] {200, 1000}) tasks.add(() -> beats(mvc, every, .5, false));
      Main.together(tasks.toArray(Callable[]::new));
      System.out.println();
      Main.together(
          () ->
              first("P6", "MVC, Flux merged with a beat every 500 ms", mvc, upstream, "beat", 500),
          () -> emitter(mvc, upstream, false),
          () -> emitter(mvc, upstream, true));
    }
  }

  /**
   * Three suppliers of 100, 300 and 8000 ms; the client leaves after a second, or between two
   * beats.
   */
  static String first(String p, String name, Proc app, Upstream upstream, String id, int beat)
      throws Exception {
    var client = new Sse(app.port, "/first?id=" + id + "&beat=" + beat, true);
    Thread.sleep(beat == 0 ? 1000 : 1250);
    long left = client.leave();
    var slow = ended(upstream, id + "-8000");
    var seen =
        client.lines.stream()
            .filter(l -> l.text().startsWith("data:"))
            .map(l -> l.ms() + " ms")
            .collect(Collectors.joining(", "));
    var cancel = app.event(id + " cancel ", 500);
    return p
        + " "
        + name
        + ": events after "
        + seen
        + "; client leaves; the 8 s supplier "
        + (slow.callerLeft()
            ? "sees its caller leave " + (slow.end() - left) + " ms later"
            : "answers in full, " + (slow.end() - left) + " ms after the client left")
        + (cancel == null ? "" : "\n   cancelled by " + cancel.text().substring(id.length() + 8));
  }

  private static Upstream.Call ended(Upstream upstream, String id) throws InterruptedException {
    for (int i = 0; i < 1200; i++) {
      var call = upstream.calls.get(id);
      if (call != null) return call;
      Thread.sleep(10);
    }
    throw new IllegalStateException("no such call: " + id);
  }

  /** The client asks and then does not read. */
  static String unread(String name, Proc app) throws Exception {
    try (var _ = new Sse(app.port, "/fast", false)) {
      Thread.sleep(1000);
      var one = app.ask("produced");
      Thread.sleep(2000);
      return "P1 %s: nobody reads, items of 64 KB produced after 1 s: %s, after 3 s: %s"
          .formatted(name, one, app.ask("produced"));
    }
  }

  /** Leaves in the middle of a heartbeat interval. */
  static String beats(Proc app, int every, double phase, boolean read) throws Exception {
    var id = "every" + every + "-" + phase + read;
    var client = new Sse(app.port, "/beats?id=" + id + "&every=" + every, read);
    var first = app.event(id + " beat ok", 5000);
    Thread.sleep(Math.max(0, first.at() - System.currentTimeMillis()) + (long) (every * phase));
    long left = client.leave();
    var failed = app.event(id + " beat failed", 4L * every + 1000);
    long fine =
        app.events.stream().filter(e -> e.text().equals(id + " beat ok") && e.at() > left).count();
    return "P5 a beat every %4d ms, %s: %d fine after the client left, then after %d ms = %.1f intervals: %s"
        .formatted(
            every,
            read ? "client had read everything" : "client left unread data     ",
            fine,
            failed.at() - left,
            (failed.at() - left) / (double) every,
            failed.text().substring((id + " beat failed ").length()));
  }

  /** A virtual thread waits in RestClient for 8 s, the client leaves after one. */
  static String emitter(Proc app, Upstream upstream, boolean interrupt) throws Exception {
    var id = "interrupt-" + interrupt;
    var client = new Sse(app.port, "/emitter?id=" + id + "&interrupt=" + interrupt, true);
    Thread.sleep(1200);
    long left = client.leave();
    var failed = app.event(id + " beat failed", 5000);
    var completion = app.event(id + " completion", 5000);
    var call = app.event(id + " call", 12_000);
    var slow = ended(upstream, id + "-8000");
    return """
    P7 MVC, RestClient, %s: beat fails after %d ms, onCompletion after %d ms,
       "%s" after %d ms, the supplier %s after %d ms\
    """
        .formatted(
            interrupt ? "onCompletion interrupts the caller" : "nobody interrupts",
            failed.at() - left,
            completion.at() - left,
            call.text().substring(id.length() + 1),
            call.at() - left,
            slow.callerLeft() ? "sees its caller leave" : "answers in full",
            slow.end() - left);
  }
}
