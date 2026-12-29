package lab.httpservice;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 23-http-service-client
/// ```
///
/// Needs the MySQL of bin/up, uses its own database lesson_23 there and drops it afterwards.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int READ = 600, LATE = 1500;
  static final List<String> NAMES = List.of("alpha", "beta", "gamma");

  record Seen(String name, String line, String type, boolean upgrade, String trace, String body) {}

  record Answer(int status, String body, long ms) {
    /** What the response says about one supplier, whatever the order of the fields. */
    String of(String name) {
      for (var m = Pattern.compile("\\{[^{}]*\"status\"[^{}]*}").matcher(body); m.find(); )
        if (m.group().contains('"' + name + '"'))
          return m.group().replaceAll(".*\"status\"\\s*:\\s*\"(\\w+)\".*", "$1");
      return "missing";
    }
  }

  static final List<Seen> seen = new CopyOnWriteArrayList<>();
  static final Map<String, Integer> faults =
      new ConcurrentHashMap<>(); // supplier to status, or LATE
  static int failed =
      1; // until the last check is done, so that an exception never looks like a pass
  static String base;

  static void run(Path jar) throws Exception {
    sql("drop database if exists lesson_23", "create database lesson_23");
    var dir = Files.createTempDirectory("lab-modern");
    var log = dir.resolve("modern.log");
    var suppliers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1000);
    suppliers.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    suppliers.createContext("/", ModernCheck::supplier);
    suppliers.start();
    Process modern = null;
    try {
      var extract =
          new ProcessBuilder(
                  java(),
                  "-Djarmode=tools",
                  "-jar",
                  jar.toAbsolutePath().toString(),
                  "extract",
                  "--force",
                  "--destination",
                  dir.toString())
              .redirectErrorStream(true)
              .start();
      var out = new String(extract.getInputStream().readAllBytes());
      if (extract.waitFor() != 0) throw new IllegalStateException(out);
      var process =
          modern =
              new ProcessBuilder(
                      java(),
                      "-Xmx512m",
                      "-Duser.timezone=Asia/Shanghai",
                      "-cp",
                      dir.resolve(jar.getFileName())
                          + File.pathSeparator
                          + dir.resolve("lib")
                          + "/*",
                      "lab.modern.ModernApp",
                      "--server.port=0",
                      "--supplier.url=http://127.0.0.1:" + suppliers.getAddress().getPort(),
                      "--supplier.allowed-addresses=127.0.0.1",
                      "--supplier.read-timeout=" + READ + "ms",
                      "--spring.datasource.url=" + MYSQL + "lesson_23" + OPTIONS,
                      "--spring.jpa.hibernate.ddl-auto=create",
                      "--management.opentelemetry.tracing.export.otlp.endpoint=http://127.0.0.1:"
                          + suppliers.getAddress().getPort()
                          + "/v1/traces",
                      "--management.endpoints.web.exposure.include=beans,metrics")
                  .redirectErrorStream(true)
                  .redirectOutput(log.toFile())
                  .start();
      Runtime.getRuntime().addShutdownHook(new Thread(process::destroyForcibly));
      var port = port(process, log);
      if (port == null) {
        var lines = Files.readAllLines(log);
        verdict(
            false,
            "modern starts",
            String.join("\n        ", lines.subList(Math.max(0, lines.size() - 15), lines.size())));
      } else {
        base = "http://127.0.0.1:" + port;
        checks();
        failed--;
      }
    } finally {
      if (modern != null) modern.destroyForcibly().waitFor();
      suppliers.stop(0);
      sql("drop database if exists lesson_23");
      try (var files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
      }
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
      System.exit(failed == 0 ? 0 : 1);
    }
  }

  static void checks() throws Exception {
    for (int i = 0; i < 20; i++) search(); // warm up
    var beans = get("/actuator/beans");
    for (var name : NAMES) {
      var m = Pattern.compile("\"" + name + "#(lab\\.modern[^\"]*)\"").matcher(beans);
      verdict(
          m.find(),
          "group " + name + " has an HTTP Service interface",
          "no bean named " + name + "#lab.modern...");
    }
    seen.clear();
    var a = search();
    verdict(
        a.status == 200 && NAMES.stream().allMatch(n -> a.of(n).equals("NO_OFFERS")),
        "a search asks all three",
        a);
    request("alpha", "GET /alpha/search?from=HKG&to=TPE&date=2027-03-01", null);
    request("beta", "GET /beta/search?from=HKG&to=TPE&date=2027-03-01", null);
    request("gamma", "POST /gamma/soap", "application/octet-stream");
    verdict(
        seen.stream()
            .anyMatch(s -> s.name.equals("gamma") && s.body.contains("<agency>演示旅行社</agency>")),
        "    gamma can read the agency name in GB18030",
        seen);
    verdict(
        seen.stream().noneMatch(Seen::upgrade),
        "    still HTTP/1.1, nobody asks for an upgrade",
        seen);
    verdict(
        seen.stream().map(Seen::trace).distinct().count() == 1
            && !seen.getFirst().trace.equals("none"),
        "    still one trace for all three",
        seen.stream().map(Seen::trace).toList());
    var metrics = get("/actuator/metrics/http.client.requests");
    verdict(
        metrics.contains("/alpha/search?{queryParam-from}")
            && metrics.contains("/beta/search?{queryParam-from}"),
        "    alpha and beta were called through @RequestParam of an interface",
        metrics);

    for (var name : NAMES) {
      faults.put(name, LATE);
      var late = search();
      verdict(
          late.of(name).equals("FAILED") && others(late, name) && late.ms < 2 * READ,
          name
              + " answers after "
              + LATE
              + " ms: FAILED after "
              + late.ms
              + " ms, the others are fine",
          late);
      faults.clear();
    }
    fault("alpha", 429, "RATE_LIMITED", 1);
    fault("beta", 500, "FAILED", 2);
    fault("gamma", 404, "FAILED", 1);
  }

  static void fault(String name, int status, String expected, int calls) throws Exception {
    seen.clear();
    faults.put(name, status);
    var a = search();
    faults.clear();
    long called = seen.stream().filter(s -> s.name.equals(name)).count();
    verdict(
        a.of(name).equals(expected) && others(a, name) && called == calls,
        name + " answers " + status + ": " + expected + ", " + calls + " calls",
        called + " calls, " + a);
  }

  static boolean others(Answer a, String name) {
    return NAMES.stream().filter(n -> !n.equals(name)).allMatch(n -> a.of(n).equals("NO_OFFERS"));
  }

  static void request(String name, String line, String type) {
    var all = seen.stream().filter(s -> s.name.equals(name)).toList();
    verdict(
        all.size() == 1
            && all.getFirst().line.equals(line)
            && (type == null || type.equals(all.getFirst().type)),
        "    " + line,
        all);
  }

  static void supplier(HttpExchange x) {
    try {
      var name = x.getRequestURI().getPath().split("/")[1];
      var headers = x.getRequestHeaders();
      if (!NAMES.contains(name)) {
        x.getRequestBody().readAllBytes();
        Peer.answer(x, 200, "application/json", "{}");
        return;
      } // the spans of modern
      seen.add(
          new Seen(
              name,
              x.getRequestMethod() + " " + x.getRequestURI(),
              headers.getFirst("Content-Type"),
              headers.containsKey("Upgrade"),
              headers.containsKey("traceparent")
                  ? headers.getFirst("traceparent").split("-")[1]
                  : "none",
              new String(x.getRequestBody().readAllBytes(), Peer.GB18030)));
      int fault = faults.getOrDefault(name, 200);
      if (fault == LATE) {
        Thread.sleep(LATE);
        fault = 200;
      }
      switch (name) {
        case "gamma" ->
            Peer.answer(
                x,
                fault,
                "text/xml;charset=GB18030",
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>");
        case "alpha" -> Peer.answer(x, fault, "application/json", "{\"offers\":[]}");
        default -> Peer.answer(x, fault, "application/json", "{\"items\":[]}");
      }
    } catch (Exception e) {
      x.close();
    }
  }

  static Answer search() throws Exception {
    long t = System.nanoTime();
    var r =
        send(
            HttpRequest.newBuilder(URI.create(base + "/quotes"))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}")));
    return new Answer(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
  }

  static String get(String path) throws Exception {
    return send(HttpRequest.newBuilder(URI.create(base + path))).body();
  }

  static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      return client.send(
          request.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  static String port(Process p, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return m.group(1);
      if (p.waitFor(200, TimeUnit.MILLISECONDS)) return null;
    }
    return null;
  }

  static String java() {
    return Path.of(System.getProperty("java.home"), "bin/java").toString();
  }

  static void sql(String... statements) throws Exception {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   " + seen));
  }
}
