package lab.observability;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Starts Jaeger, then one JVM per configuration, and reads the traces back from the query API of
 * Jaeger.
 */
class Observability {
  static final List<Process> children = new java.util.concurrent.CopyOnWriteArrayList<>();
  static final String ALL = "--management.tracing.sampling.probability=1",
      NO_PUSH = "--management.otlp.metrics.export.enabled=false";

  static void main() throws Exception {
    long t0 = System.nanoTime();
    Runtime.getRuntime()
        .addShutdownHook(new Thread(() -> children.forEach(Process::destroyForcibly)));
    var check = System.getenv("LAB_CHECK");
    try (var jaeger = new Jaeger()) {
      if (check != null) {
        ExerciseCheck.run(Path.of(check), jaeger);
      } else run(jaeger);
    }
    System.out.printf("%ntotal %.0f s%n", (System.nanoTime() - t0) / 1e9);
    if (check != null && ExerciseCheck.failed > 0) System.exit(1);
  }

  static void run(Jaeger jaeger) throws Exception {
    var export = "--management.opentelemetry.tracing.export.otlp.endpoint=" + jaeger.otlp;
    var out = child("handover", ALL, NO_PUSH, export);

    section("must 1: one request, three suppliers, two SQL statements, read back from Jaeger");
    for (var mode : List.of("PLAIN", "CONTEXT_EXECUTOR")) {
      var ids = traces(out, mode);
      System.out.printf(
          "%s   %s: %d trace(s) for one request%n",
          mode.equals("PLAIN") ? "P1" : "P2", mode, ids.size());
      if (mode.equals("PLAIN")) {
        System.out.println("     every WARN and ERROR in the log of that JVM:");
        logs(out, "P1", l -> l.contains(" WARN ") || l.contains("ERROR "));
      }
      for (var id : ids) {
        var spans = jaeger.trace(id, mode.equals("PLAIN") ? 1 : 10);
        System.out.println("     trace " + id + ", " + spans.size() + " spans");
        Span.waterfall(spans);
        if (!mode.equals("PLAIN")) {
          var longest =
              spans.stream().max(java.util.Comparator.comparingLong(Span::duration)).orElseThrow();
          var slowest = Span.slowest(spans);
          System.out.printf(
              "P2   longest span: %s %.1f ms   most time of its own: %s %s %.1f ms%n",
              longest.name(),
              longest.duration() / 1e3,
              slowest.name(),
              slowest.detail(),
              slowest.self(spans) / 1e3);
        }
      }
    }

    section("must 2: one instrumentation, a metric and a span");
    print(out, "P3");
    print(
        child("annotated", ALL, NO_PUSH, "--management.observations.annotations.enabled=true"),
        "P3");
    var many = child("cardinality", NO_PUSH);
    print(many, "P4");
    logs(many, "P4", l -> l.contains("WARN"));

    section("other threads");
    print(out, "P5");
    System.out.println("     the log of MDC_BY_HAND, connected until the first call returns:");
    var id = traces(out, "MDC_BY_HAND").getFirst();
    logs(
        out.stream().dropWhile(l -> l.startsWith("@") || !l.contains(id)).toList(),
        "P5",
        l -> l.contains("quote request") || l.contains("call"));

    section("log, sampling, headers");
    var defaults = child("defaults");
    logs(
        defaults,
        "P6",
        l ->
            l.contains("Started Child")
                || l.contains("outside of any")
                || l.contains("quote request")
                || l.contains("calling beta")
                || l.contains("not sampled"));
    print(defaults, "P7");
    print(out, "P8");

    section("semantic conventions");
    print(child("names", ALL, NO_PUSH), "P9");
    print(
        child(
            "names",
            ALL,
            NO_PUSH,
            "--management.observations.conventions=open-telemetry",
            "--management.observations.http.server.requests.name=my.requests"),
        "P9");

    section("SQL spans from the JDBC library of OpenTelemetry instead of datasource-micrometer");
    out =
        child(
            "sql",
            ALL,
            NO_PUSH,
            export,
            "--jdbc.datasource-proxy.enabled=false",
            "--lab.otel-jdbc=true");
    Span.waterfall(jaeger.trace(traces(out, "SQL").getFirst(), 6));

    section("where the starter sends metrics");
    print(defaults, "extra");
    logs(defaults, "extra", l -> l.contains("metrics") && l.contains("WARN"));
    System.out.println(
        "extra management.opentelemetry.otlp.endpoint, the common setting, pointed at Jaeger:");
    logs(
        child(
            "request",
            ALL,
            "--management.otlp.metrics.export.step=1s",
            "--management.opentelemetry.otlp.endpoint=" + jaeger.otlp.replace("/v1/traces", "")),
        "extra",
        l -> l.contains("ERROR") || l.contains("WARN") || l.contains("xception"));
  }

  static List<String> child(String... args) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                "lab.observability.Child"));
    command.addAll(List.of(args));
    var p = new ProcessBuilder(command).redirectErrorStream(true).start();
    children.add(p);
    var out = new String(p.getInputStream().readAllBytes()).lines().toList();
    if (p.waitFor() != 0)
      throw new IllegalStateException("child " + args[0] + " failed\n" + String.join("\n", out));
    children.remove(p);
    return out;
  }

  static List<String> traces(List<String> out, String mode) {
    var line =
        out.stream()
            .filter(l -> l.startsWith("@trace " + mode + " "))
            .findFirst()
            .orElseThrow()
            .split(" ");
    return Stream.concat(
            Stream.of(line[2]), Stream.of(line[3].split(",")).filter(t -> !t.equals(line[2])))
        .toList(); // the request first
  }

  static void print(List<String> out, String id) {
    out.stream()
        .filter(l -> l.startsWith("@" + id))
        .forEach(l -> System.out.println(l.substring(1)));
  }

  static void logs(List<String> out, String id, java.util.function.Predicate<String> wanted) {
    out.stream()
        .filter(l -> !l.startsWith("@"))
        .filter(wanted)
        .limit(7)
        .forEach(l ->
            System.out.printf(
                "%-5s| %s%n", id, l.length() > 330 ? l.substring(0, 330) + "..." : l));
  }

  static void section(String title) {
    System.out.println("\n=== " + title);
  }
}
