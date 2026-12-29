import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;

/// Three simulated suppliers in one process, no dependencies: `java MockSupplier.java [port]`.
///
/// ```
/// alpha  GET  /alpha/search   JSON
/// beta   GET  /beta/search    JSON, other field names, price in cents
/// gamma  POST /gamma/soap     SOAP, bytes in GB18030 in both directions
/// ```
///
/// Answers depend only on the query, never on the clock, so two services can be compared.
///
/// Origin codes that trigger one fixed fault:
///
/// - `NIL`: nobody has offers
/// - `LIM`: alpha 429
/// - `ERR`: beta 500
/// - `SLO`: beta answers after 3 s
/// - `CUT`: alpha drops the connection mid-body
///
/// Runtime knobs for load tests, until the next call or restart:
///
/// ```
/// POST /admin/alpha?latencyMs=200&errorEvery=10&padBytes=100000&cut=true
/// ```
public class MockSupplier {
  record Knobs(int latencyMs, int errorEvery, int padBytes, boolean cut) {}

  record Flight(String no, String carrier, String cabin, int cents, String baggage, String time) {}

  static final Charset GB = Charset.forName("GB18030");
  static final Map<String, Knobs> KNOBS = new ConcurrentHashMap<>();
  static final Map<String, AtomicLong> CALLS = new ConcurrentHashMap<>();

  public static void main(String[] a) throws IOException {
    int port = a.length > 0 ? Integer.parseInt(a[0]) : 18090;
    var s = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 4096);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    s.createContext("/health", x -> send(x, 200, "text/plain", "ok".getBytes(), false));
    s.createContext("/admin/", MockSupplier::admin);
    s.createContext("/alpha/search", x -> json(x, "alpha"));
    s.createContext("/beta/search", x -> json(x, "beta"));
    s.createContext("/gamma/soap", MockSupplier::soap);
    s.start();
    System.out.println("mock-supplier on " + port);
  }

  static void admin(HttpExchange x) throws IOException {
    var q = query(x);
    var name = x.getRequestURI().getPath().substring("/admin/".length());
    var k =
        new Knobs(
            num(q, "latencyMs"),
            num(q, "errorEvery"),
            num(q, "padBytes"),
            Boolean.parseBoolean(q.get("cut")));
    KNOBS.put(name, k);
    CALLS.put(name, new AtomicLong());
    send(x, 200, "text/plain", (name + " " + k + "\n").getBytes(), false);
  }

  static void json(HttpExchange x, String name) throws IOException {
    var q = query(x);
    String from = q.getOrDefault("from", ""), date = q.get("date");
    if (refused(x, name, from)) return;
    var out =
        new StringJoiner(
            ",", name.equals("alpha") ? "{\"offers\":[" : "{\"items\":[", "]" + pad(name) + "}");
    for (var f : flights(name, from, q.get("to"), date)) {
      var baggage = f.baggage == null ? "null" : "\"" + f.baggage + "\"";
      out.add(
          name.equals("alpha")
              ? """
              {"flightNo":"%s","carrier":"%s","cabin":"%s","price":%s,"currency":"CNY","baggage":%s,"departAt":"%sT%s:00","validUntil":"%sT00:00:00+08:00"}\
              """
                  .formatted(f.no, f.carrier, f.cabin, yuan(f.cents), baggage, date, f.time, date)
              : """
              {"flight":"%s","airline":"%s","class":"%s","amountCents":%d,"currency":"CNY","baggage":%s,"departure":"%sT%s:00","expires":"%sT00:00:00+08:00"}\
              """
                  .formatted(f.no, f.carrier, f.cabin, f.cents, baggage, date, f.time, date));
    }
    send(
        x,
        200,
        "application/json",
        out.toString().getBytes(StandardCharsets.UTF_8),
        cut(name, from));
  }

  static void soap(HttpExchange x) throws IOException {
    var body = new String(x.getRequestBody().readAllBytes(), GB);
    String from = tag(body, "from"), date = tag(body, "date");
    if (refused(x, "gamma", from)) return;
    // The agency name arrives garbled when the caller encodes with the wrong charset.
    if (!"演示旅行社".equals(tag(body, "agency"))) {
      send(x, 500, "text/xml", "<fault>unknown agency</fault>".getBytes(), false);
      return;
    }
    var out =
        new StringBuilder(
            "<soap:Envelope"
                + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                + " xmlns=\"urn:gamma\">");
    for (var f : flights("gamma", from, tag(body, "to"), date))
      out.append(
          "<fare><flightNo>%s</flightNo><carrier>%s</carrier><cabin>%s</cabin><price>%s</price><currency>CNY</currency>%s<departAt>%sT%s:00</departAt><validUntil>%sT00:00:00+08:00</validUntil></fare>"
              .formatted(
                  f.no,
                  f.carrier,
                  f.cabin,
                  yuan(f.cents),
                  f.baggage == null ? "" : "<baggage>" + f.baggage + "</baggage>",
                  date,
                  f.time,
                  date));
    out.append("</searchResponse></soap:Body></soap:Envelope>");
    send(x, 200, "text/xml;charset=GB18030", out.toString().getBytes(GB), cut("gamma", from));
  }

  /** Two flights per supplier, derived from the query text only. */
  static List<Flight> flights(String name, String from, String to, String date) {
    if (from.equals("NIL")) return List.of();
    int seed = 0;
    for (char c : (name + from + to + date).toCharArray()) seed = (seed * 31 + c) & 0xFFFFFF;
    var carrier =
        switch (name) {
          case "alpha" -> "示例航空";
          case "beta" -> "Demo Air \\\"北\\\"";
          default -> "蓝天航空(測試)";
        };
    var code =
        switch (name) {
          case "alpha" -> "XA";
          case "beta" -> "XB";
          default -> "XG";
        };
    int cents = 80_000 + seed % 90_000, no = 100 + seed % 800;
    return List.of(
        new Flight(code + no, carrier, "ECONOMY", cents, null, "08:30"),
        new Flight(code + (no + 1), carrier, "BUSINESS", cents * 3, "2 x 23KG", "19:05"));
  }

  static boolean refused(HttpExchange x, String name, String from) throws IOException {
    var k = KNOBS.get(name);
    int wait = k == null ? 0 : k.latencyMs;
    if (name.equals("beta") && from.equals("SLO")) wait = 3000;
    if (wait > 0)
      try {
        Thread.sleep(wait);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    int status = 0;
    if (name.equals("alpha") && from.equals("LIM")) status = 429;
    if (name.equals("beta") && from.equals("ERR")) status = 500;
    if (k != null && k.errorEvery > 0 && CALLS.get(name).incrementAndGet() % k.errorEvery == 0)
      status = 500;
    if (status != 0)
      send(x, status, "application/json", "{\"message\":\"simulated\"}".getBytes(), false);
    return status != 0;
  }

  static boolean cut(String name, String from) {
    var k = KNOBS.get(name);
    return k != null && k.cut || name.equals("alpha") && from.equals("CUT");
  }

  static String pad(String name) {
    var k = KNOBS.get(name);
    return k == null || k.padBytes == 0 ? "" : ",\"pad\":\"" + "x".repeat(k.padBytes) + "\"";
  }

  static void send(HttpExchange x, int status, String type, byte[] body, boolean cut)
      throws IOException {
    x.getRequestBody().readAllBytes();
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(status, body.length);
    // Fewer bytes than Content-Length, then close: the caller sees the connection drop half way.
    x.getResponseBody().write(body, 0, cut ? body.length / 2 : body.length);
    x.getResponseBody().flush();
    x.close();
  }

  static String yuan(int cents) {
    return "%d.%02d".formatted(cents / 100, cents % 100);
  }

  static int num(Map<String, String> q, String k) {
    return Integer.parseInt(q.getOrDefault(k, "0"));
  }

  static String tag(String xml, String t) {
    Matcher m = Pattern.compile("<(?:\\w+:)?" + t + ">([^<]*)<").matcher(xml);
    return m.find() ? m.group(1) : "";
  }

  static Map<String, String> query(HttpExchange x) {
    var m = new HashMap<String, String>();
    var raw = x.getRequestURI().getQuery();
    if (raw != null)
      for (var p : raw.split("&")) {
        var kv = p.split("=", 2);
        m.put(kv[0], kv.length > 1 ? kv[1] : "");
      }
    return m;
  }
}
