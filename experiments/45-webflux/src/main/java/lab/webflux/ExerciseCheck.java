package lab.webflux;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Starts the exercise with the suppliers of this repository, looks at the stream and the sends. */
class ExerciseCheck {
  static final int STREAMS = 100;
  static final Pattern SEND = Pattern.compile("SEND (\\d+) (\\d+) (\\S+) (ok|failed)(.*)");

  static int failed = 1; // until the last check is done, so an exception never looks like a pass

  /** A line of LoggedEmitter. */
  record Send(int stream, long at, String kind, boolean ok) {}

  record Event(long ms, String name, String data) {}

  /** The suppliers of the repository, on a free port. */
  static class Suppliers implements AutoCloseable {
    static final Charset GB = Charset.forName("GB18030");
    final int port;
    private final Proc proc;

    Suppliers() throws Exception {
      try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        port = s.getLocalPort();
      }
      var source = Path.of(Proc.classPath()).resolve("../../../../mock-supplier/MockSupplier.java");
      proc = new Proc(List.of(source.normalize().toString(), "" + port));
      for (int i = 0; proc.log.stream().noneMatch(l -> l.startsWith("mock-supplier on")); i++) {
        if (i > 200) throw new IllegalStateException("no suppliers: " + proc.log);
        Thread.sleep(50);
      }
    }

    String url() {
      return "http://127.0.0.1:" + port;
    }

    void latency(String name, int ms) throws Exception {
      send("/admin/" + name + "?latencyMs=" + ms, new byte[0]);
    }

    private String send(String path, byte[] body) throws Exception {
      var request = HttpRequest.newBuilder(URI.create(url() + path));
      if (body != null) request.POST(HttpRequest.BodyPublishers.ofByteArray(body));
      return new String(
          Proc.HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray()).body(), GB);
    }

    /** The lowest price of one supplier, asked directly. */
    BigDecimal lowest(String name, String from, String date) throws Exception {
      var path = "/" + name + "/search?from=" + from + "&to=TPE&date=" + date;
      var soap =
          "<search><agency>演示旅行社</agency><from>%s</from><to>TPE</to><date>%s</date></search>"
              .formatted(from, date);
      return switch (name) {
        case "alpha" -> lowest(send(path, null), "\"price\":([\\d.]+)");
        case "beta" -> lowest(send(path, null), "\"amountCents\":(\\d+)").movePointLeft(2);
        default -> lowest(send("/gamma/soap", soap.getBytes(GB)), "<price>([\\d.]+)<");
      };
    }

    private static BigDecimal lowest(String text, String price) {
      return Pattern.compile(price)
          .matcher(text)
          .results()
          .map(m -> new BigDecimal(m.group(1)))
          .min(BigDecimal::compareTo)
          .orElseThrow();
    }

    @Override
    public void close() throws Exception {
      proc.close();
    }
  }

  static Proc start(Path jar, Suppliers suppliers, String readTimeout) throws Exception {
    if (!Files.exists(jar))
      throw new IllegalStateException(
          jar + " is missing, first run bin/build experiments/45-webflux/exercise");
    var proc =
        new Proc(
            List.of(
                "-Xmx256m",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--logging.level.root=info",
                "--supplier.url=" + suppliers.url(),
                "--supplier.read-timeout=" + readTimeout));
    for (int i = 0; i < 400; i++) {
      for (var l : proc.log) {
        var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(l);
        if (m.find()) proc.port = Integer.parseInt(m.group(1));
      }
      if (proc.port > 0) return proc;
      Thread.sleep(50);
    }
    throw new IllegalStateException("the exercise does not start:\n" + String.join("\n", proc.log));
  }

  static String path(String from, String date) {
    return "/quotes/stream?from=" + from + "&to=TPE&departDate=" + date;
  }

  // ----

  static void run(Path jar) throws Exception {
    try (var suppliers = new Suppliers();
        var app = start(jar, suppliers, "2s");
        var patient = start(jar, suppliers, "10s")) {
      if (ready(app) && ready(patient)) {
        inOrder(app, suppliers);
        hundred(app, suppliers);
        leaves(patient, suppliers);
        failed--;
      }
    } finally {
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
    }
    System.exit(failed == 0 ? 0 : 1);
  }

  /** The first request loads classes, so it is not judged. */
  static boolean ready(Proc app) throws Exception {
    try (var client = new Sse(app.port, path("NIL", "2027-03-01"), true)) {
      boolean ended = client.end(10_000);
      var events = events(client);
      if (ended && !events.isEmpty() && !sends(app, 0).isEmpty()) return true;
      verdict(
          false,
          "GET /quotes/stream gives an event stream that ends, and it is a LoggedEmitter",
          "events " + events + ", first lines " + client.lines.stream().limit(3).toList());
      return false;
    }
  }

  /** Beta answers after 3 s, the gateway gives up after 2. */
  static void inOrder(Proc app, Suppliers suppliers) throws Exception {
    var date = "2027-03-01";
    var cheapest =
        suppliers.lowest("alpha", "SLO", date).min(suppliers.lowest("gamma", "SLO", date));
    int before = last(app);
    try (var client = new Sse(app.port, path("SLO", date), true)) {
      boolean ended = client.end(10_000);
      var events = events(client);
      var early = events.stream().filter(e -> e.ms < 1000).toList();
      verdict(
          early.size() == 2 && of(early, "alpha", "OK") == 1 && of(early, "gamma", "OK") == 1,
          "SLO: alpha and gamma arrive within 1 s",
          events);
      verdict(
          events.stream()
              .anyMatch(e -> of(List.of(e), "beta", "FAILED") == 1 && e.ms > 1800 && e.ms < 2800),
          "SLO: beta is reported as FAILED after about 2 s",
          events);
      long beats = client.lines.stream().filter(l -> l.text().startsWith(":")).count();
      verdict(beats >= 1, "SLO: a heartbeat fills the gap", beats + " heartbeats");
      verdict(
          !events.isEmpty() && good(events, cheapest),
          "SLO: one done, it comes last and has the lowest price, " + cheapest,
          events);
      verdict(ended, "SLO: the stream ends", "still open after 10 s");
    }
    Thread.sleep(2500);
    var sends = sends(app, before);
    var after =
        sends.stream().dropWhile(s -> !s.kind.equals("done")).skip(1).map(Send::kind).toList();
    verdict(after.isEmpty(), "SLO: nothing is sent after done, not even a heartbeat", after);
  }

  /** All suppliers answer at the same moment, again and again. */
  static void hundred(Proc app, Suppliers suppliers) throws Exception {
    // a day on which beta is the cheapest, it is neither the first nor the last of the three
    var day = LocalDate.parse("2027-03-01");
    BigDecimal cheapest;
    while (true) {
      cheapest = suppliers.lowest("beta", "HKG", day.toString());
      if (cheapest.compareTo(suppliers.lowest("alpha", "HKG", day.toString())) < 0
          && cheapest.compareTo(suppliers.lowest("gamma", "HKG", day.toString())) < 0) break;
      day = day.plusDays(1);
    }
    for (var name : List.of("alpha", "beta", "gamma")) suppliers.latency(name, 40);
    int before = last(app);
    Map<String, Integer> wrong = new TreeMap<>();
    for (int i = 0; i < STREAMS; i++)
      try (var client = new Sse(app.port, path("HKG", day.toString()), true)) {
        boolean ended = client.end(5000);
        var events = events(client);
        if (!ended || events.size() != 4 || !good(events, cheapest))
          wrong.merge(
              ended ? events.stream().map(Event::name).toList().toString() : "does not end",
              1,
              Integer::sum);
      }
    verdict(
        wrong.isEmpty(),
        STREAMS
            + " streams, all suppliers equally fast: always three supplier events, then one done"
            + " with the lowest price",
        wrong);
    Thread.sleep(1500);
    var sends = sends(app, before);
    long done = sends.stream().filter(s -> s.kind.equals("done")).count();
    long rejected = sends.stream().filter(s -> !s.ok).count();
    verdict(
        done == STREAMS && rejected == 0,
        "    the service tried to send done " + STREAMS + " times, and no send failed",
        done + " times done, " + rejected + " sends failed");
  }

  /** The client leaves while beta needs 8 s and the gateway would wait for it. */
  static void leaves(Proc app, Suppliers suppliers) throws Exception {
    for (var name : List.of("alpha", "gamma")) suppliers.latency(name, 0);
    suppliers.latency("beta", 8000);
    int before = last(app);
    long start = System.currentTimeMillis(), left;
    try (var client = new Sse(app.port, path("HKG", "2027-03-01"), true)) {
      Thread.sleep(1500);
      left = client.leave();
      var events = events(client);
      verdict(events.size() == 2, "client leaves after 1.5 s: it had alpha and gamma", events);
    }
    Thread.sleep(start + 8000 + 1500 - System.currentTimeMillis());
    var sends = sends(app, before);
    for (var s : sends)
      System.out.printf(
          "          %5d ms  %-9s %s%n", s.at - start, s.kind, s.ok ? "ok" : "failed");
    var tail = sends.stream().dropWhile(Send::ok).toList();
    verdict(
        !tail.isEmpty()
            && tail.getFirst().kind.equals("heartbeat")
            && tail.getFirst().at - left < 3500,
        "    a heartbeat is the first send that fails, within 3.5 s",
        tail.isEmpty() ? "no send failed" : tail.getFirst());
    verdict(
        tail.size() == 1,
        "    after that nothing is sent, also not when beta answers at 8000 ms",
        tail.isEmpty() ? "no send failed" : tail.stream().skip(1).map(Send::kind).toList());
  }

  // ----

  static List<Event> events(Sse client) {
    var events = new ArrayList<Event>();
    String name = "message";
    for (var l : client.lines)
      if (l.text().startsWith("event:")) name = l.text().substring(6).strip();
      else if (l.text().startsWith("data:")) {
        events.add(new Event(l.ms(), name, l.text().substring(5).strip()));
        name = "message";
      }
    return events;
  }

  /** How many events report this status of this supplier. */
  static long of(List<Event> events, String supplier, String status) {
    return events.stream()
        .filter(e -> e.name.equals("supplier"))
        .filter(e -> e.data.contains("\"name\":\"" + supplier + "\""))
        .filter(e -> e.data.contains("\"status\":\"" + status + "\""))
        .count();
  }

  /** Every supplier once, then done with the right price, then nothing. */
  static boolean good(List<Event> events, BigDecimal cheapest) {
    for (var name : List.of("alpha", "beta", "gamma"))
      if (events.stream()
              .filter(e -> e.name.equals("supplier"))
              .filter(e -> e.data.contains("\"name\":\"" + name + "\""))
              .count()
          != 1) return false;
    var last = events.getLast();
    if (events.size() != 4 || !last.name.equals("done")) return false;
    var price = Pattern.compile("\"cheapest\":\\{[^}]*\"price\":\"?([\\d.]+)").matcher(last.data);
    return price.find() && new BigDecimal(price.group(1)).compareTo(cheapest) == 0;
  }

  /** The attempts of all streams that are newer than this one. */
  static List<Send> sends(Proc app, int newerThan) {
    var sends = new ArrayList<Send>();
    for (var l : app.log) {
      var m = SEND.matcher(l);
      if (m.matches() && Integer.parseInt(m.group(1)) > newerThan)
        sends.add(
            new Send(
                Integer.parseInt(m.group(1)),
                Long.parseLong(m.group(2)),
                m.group(3),
                m.group(4).equals("ok")));
    }
    return sends;
  }

  static int last(Proc app) {
    return sends(app, 0).stream().mapToInt(Send::stream).max().orElse(0);
  }

  static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   saw: " + seen));
  }

  // ----

  /** Keeps the exercise running for curl. */
  static void serve(Path jar) throws Exception {
    try (var suppliers = new Suppliers();
        var app = start(jar, suppliers, "2s");
        var patient = start(jar, suppliers, "10s")) {
      suppliers.latency("beta", 8000);
      System.out.println("beta answers after 3 s, the gateway waits 2 s:");
      System.out.println(
          "  curl -N 'http://127.0.0.1:" + app.port + path("SLO", "2027-03-01") + "'");
      System.out.println("beta answers after 8 s, the gateway waits 10 s, curl leaves after 1 s:");
      System.out.println(
          "  curl -N -m 1 'http://127.0.0.1:" + patient.port + path("HKG", "2027-03-01") + "'");
      System.out.println("Ctrl-C ends it. What the service sends:");
      int a = app.log.size(), b = patient.log.size();
      while (true) {
        for (; a < app.log.size(); a++) System.out.println("[2s]  " + app.log.get(a));
        for (; b < patient.log.size(); b++) System.out.println("[10s] " + patient.log.get(b));
        Thread.sleep(100);
      }
    }
  }
}
