package lab.observability;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 17-observability
/// ```
///
/// Starts modern on a random port with its own database lesson_17 in the MySQL of bin/up, which is
/// dropped afterwards.
class ExerciseCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static int failed;

  static void run(Path jar, Jaeger jaeger) throws Exception {
    sql("drop database if exists lesson_17", "create database lesson_17");
    var log = Files.createTempFile("modern", ".log");
    Process modern = null;
    failed = 1; // until the last check is done, so that an exception never looks like a pass
    try (var suppliers =
        new Suppliers(new ConcurrentHashMap<>(Map.of("alpha", 50, "beta", 400, "gamma", 70)))) {
      // sampling is not passed: that is a setting of the learner
      var start =
          new ProcessBuilder(
              Path.of(System.getProperty("java.home"), "bin/java").toString(),
              "-Duser.timezone=Asia/Shanghai",
              "-jar",
              jar.toString(),
              "--server.port=0",
              "--supplier.url=" + suppliers.url,
              "--supplier.group-timeout=700ms",
              "--spring.datasource.url=" + MYSQL + "lesson_17" + OPTIONS,
              "--spring.jpa.hibernate.ddl-auto=create",
              "--management.opentelemetry.tracing.export.schedule-delay=200ms",
              "--management.endpoints.web.exposure.include=health,metrics");
      start.environment().put("MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT", jaeger.otlp);
      modern = start.redirectErrorStream(true).redirectOutput(log.toFile()).start();
      Observability.children.add(modern);
      var port = port(modern, log);
      if (port == null) {
        verdict(false, "modern starts", tail(log));
        failed--;
        return;
      }
      var base = "http://127.0.0.1:" + port;
      quote(base); // warm-up
      one(base, suppliers, jaeger, log);
      sampled(base, suppliers);
      cancelled(base, suppliers, jaeger);
      var metric =
          send(HttpRequest.newBuilder(URI.create(base + "/actuator/metrics/quote.search")));
      verdict(
          metric.statusCode() == 200, "metric quote.search exists", "HTTP " + metric.statusCode());
      verdict(
          metric.statusCode() == 200 && !metric.body().contains("HKG"),
          "the route is not a label of the metric",
          metric.body());
      modern.destroy();
      modern.waitFor();
      var text = Files.readString(log);
      verdict(
          !text.contains("Failed to publish metrics"),
          "no metrics are pushed to a receiver that does not exist",
          "see 'Failed to publish metrics' in the log");
      failed--;
    } finally {
      if (modern != null) {
        modern.destroyForcibly().waitFor();
      }
      Files.delete(log);
      sql("drop database if exists lesson_17");
      System.out.println(
          failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED, " + failed + " problem(s)");
    }
  }

  private static void one(String base, Suppliers suppliers, Jaeger jaeger, Path log)
      throws Exception {
    suppliers.calls.clear();
    var status = quote(base);
    verdict(
        status == 200 && suppliers.calls.size() == 3,
        "POST /quotes answers and calls three suppliers",
        "HTTP " + status + ", " + suppliers.calls);
    var ids = suppliers.calls.stream().map(Suppliers.Call::traceId).distinct().toList();
    verdict(
        ids.size() == 1 && !ids.contains("none"),
        "all suppliers got a traceparent with the same trace id",
        ids);
    if (ids.contains("none")) return;
    var spans = jaeger.trace(ids.getFirst(), 6);
    Span.waterfall(spans);
    var roots = spans.stream().filter(s -> s.isRoot(spans)).toList();
    verdict(
        roots.size() == 1 && roots.getFirst().kind() == Span.SERVER,
        "the trace starts with the incoming request",
        roots.stream().map(Span::name).toList());
    var business =
        spans.stream().filter(s -> s.name().equals("quote.search")).findFirst().orElse(null);
    verdict(
        business != null, "there is a span quote.search", spans.stream().map(Span::name).toList());
    verdict(
        business != null && business.tags().values().stream().anyMatch(v -> v.contains("HKG")),
        "quote.search carries the route",
        business == null ? "" : business.tags());
    verdict(
        business != null
            && spans.stream()
                    .filter(s ->
                        s.kind() == Span.CLIENT
                            && s.tags().containsKey("http.url")
                            && below(s, business, spans))
                    .count()
                == 3,
        "three supplier calls below quote.search",
        "");
    verdict(
        spans.stream()
            .anyMatch(s ->
                s.tags().keySet().stream()
                    .anyMatch(k -> k.startsWith("jdbc.query") || k.startsWith("db.query"))),
        "the SQL is in the same trace",
        "");
    var slow = Span.slowest(spans);
    verdict(
        slow.detail().contains("beta"),
        "the slowest part is beta",
        slow.name() + " " + slow.detail());
    var lines =
        Files.readAllLines(log).stream()
            .filter(l -> l.contains("supplier=") && l.contains(ids.getFirst()))
            .toList();
    verdict(
        lines.size() == 3,
        "three log lines supplier=... with this trace id",
        lines.size() + " lines");
  }

  private static void sampled(String base, Suppliers suppliers) throws Exception {
    suppliers.calls.clear();
    for (int i = 0; i < 5; i++) quote(base);
    verdict(
        suppliers.calls.size() == 15 && suppliers.calls.stream().allMatch(Suppliers.Call::sampled),
        "every request is sampled",
        suppliers.calls.stream().filter(Suppliers.Call::sampled).count() + " of 15 calls");
  }

  /** Lesson 9 must still work: wrapping the executor must not lose the cancellation. */
  private static void cancelled(String base, Suppliers suppliers, Jaeger jaeger) throws Exception {
    suppliers.latency.put("beta", 1500);
    suppliers.calls.clear();
    quote(base);
    Thread.sleep(1200); // a call that was not cancelled needs 1500 ms to end
    var spans = jaeger.trace(suppliers.calls.getFirst().traceId(), 6);
    var beta = spans.stream().filter(s -> s.detail().contains("beta")).findFirst();
    verdict(
        beta.isPresent() && beta.get().duration() < 1_100_000,
        "beta is cancelled after 700 ms, not after 1500 ms",
        beta.map(s -> s.duration() / 1000 + " ms").orElse("no span of beta"));
  }

  private static boolean below(Span s, Span ancestor, List<Span> all) {
    for (var at = s; at != null; at = parent(at, all))
      if (at.id().equals(ancestor.id())) return true;
    return false;
  }

  private static Span parent(Span s, List<Span> all) {
    return all.stream().filter(p -> p.id().equals(s.parent())).findFirst().orElse(null);
  }

  private static int quote(String base) throws Exception {
    return send(HttpRequest.newBuilder(URI.create(base + "/quotes"))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}")))
        .statusCode();
  }

  private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return Child.HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String port(Process p, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return m.group(1);
      if (p.waitFor(200, TimeUnit.MILLISECONDS)) return null;
    }
    return null;
  }

  private static String tail(Path log) throws Exception {
    var lines = Files.readAllLines(log);
    return String.join("\n        ", lines.subList(Math.max(0, lines.size() - 15), lines.size()));
  }

  private static void sql(String... statements) throws Exception {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  private static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   " + seen));
  }
}
