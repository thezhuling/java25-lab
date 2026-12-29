package lab.observability;

import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.registry.otlp.OtlpConfig;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lab.observability.App.Handover;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs in its own JVM, one configuration each. Lines starting with @ are results for the parent,
 * the rest is the ordinary log.
 */
class Child {
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static Suppliers suppliers;

  static void main(String[] args) throws Exception {
    suppliers = new Suppliers(Map.of("alpha", 50, "beta", 400, "gamma", 70));
    var rest = List.of(args).subList(1, args.length).toArray(String[]::new);
    switch (args[0]) {
      case "handover" -> {
        try (var c = start(rest)) {
          handover(c);
          clients(c);
          mdcAccessor(c);
          annotated(c);
        }
      }
      case "annotated" -> {
        try (var c = start(rest)) {
          annotated(c);
        }
      }
      case "cardinality" -> cardinality(rest);
      case "defaults" -> {
        try (var c = start(rest)) {
          defaults(c);
        }
      }
      case "names" -> {
        try (var c = start(rest)) {
          names(c);
        }
      }
      case "sql" -> {
        try (var c = start(rest)) {
          sql(c);
        }
      }
      case "request" -> {
        try (var c = start(rest)) {
          for (int i = 0; i < 4; i++) quote(c, Handover.CONTEXT_EXECUTOR);
        }
      }
    }
    System.exit(0);
  }

  static ConfigurableApplicationContext start(String... args) {
    var all =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--lab.suppliers=" + suppliers.url,
                "--spring.application.name=quotes",
                "--management.endpoints.web.exposure.include=health,metrics,prometheus"));
    all.addAll(List.of(args));
    return new SpringApplication(App.class).run(all.toArray(String[]::new));
  }

  static void result(String format, Object... values) {
    System.out.println("@" + format.formatted(values));
  }

  static String http(ConfigurableApplicationContext c, String method, String path)
      throws Exception {
    var uri =
        URI.create(
            "http://127.0.0.1:" + c.getEnvironment().getProperty("local.server.port") + path);
    return HTTP.send(
            HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofString())
        .body();
  }

  /** Sends one POST /quotes and returns the trace id of the request. */
  static String quote(ConfigurableApplicationContext c, Handover handover) throws Exception {
    return JsonMapper.shared()
        .readTree(http(c, "POST", "/quotes?from=HKG&handover=" + handover))
        .path("trace")
        .asString();
  }

  static List<io.opentelemetry.sdk.trace.data.SpanData> spans(ConfigurableApplicationContext c) {
    c.getBean(SdkTracerProvider.class).forceFlush().join(5, TimeUnit.SECONDS);
    return c.getBean(App.Finished.class).spans;
  }

  static void handover(ConfigurableApplicationContext c) throws Exception {
    var search = c.getBean(App.Search.class);
    quote(c, Handover.CONTEXT_EXECUTOR); // warm-up
    for (Handover h : Handover.values()) {
      suppliers.calls.clear();
      search.logged.clear();
      search.loggedAfter.clear();
      var trace = quote(c, h);
      var ids = new TreeSet<>(suppliers.calls.stream().map(Suppliers.Call::traceId).toList());
      long sent = suppliers.calls.stream().filter(s -> s.traceId().equals(trace)).count(),
          logged = search.logged.values().stream().filter(trace::equals).count(),
          after = search.loggedAfter.values().stream().filter(trace::equals).count();
      ids.add(trace);
      result("trace %s %s %s", h, trace, String.join(",", ids));
      result(
          "P5   %-18s request's trace id in the log before the call: %d of 3, after it: %d of 3"
              + " (e.g. %s)   sent to suppliers: %d of 3   traces: %d",
          h, logged, after, search.loggedAfter.get("beta"), sent, ids.size());
    }
  }

  /** Is the client instrumented? Three signs: the header, a client span, a metric. */
  static void clients(ConfigurableApplicationContext c) {
    var registry = c.getBean(ObservationRegistry.class);
    client(c, "injected builder", c.getBean(RestClient.Builder.class).build());
    client(c, "RestClient.create()", RestClient.create());
    client(
        c,
        "own builder + observationRegistry",
        RestClient.builder().observationRegistry(registry).build());
  }

  private static void client(ConfigurableApplicationContext c, String what, RestClient client) {
    suppliers.calls.clear();
    long spans = clientSpans(c), metrics = clientCount(c);
    Observation.createNotStarted("caller", c.getBean(ObservationRegistry.class))
        .observe(() -> client.get().uri(suppliers.url + "/fast/one").retrieve().toBodilessEntity());
    result(
        "P8   %-36s traceparent sent: %-5b client spans: %d   http.client.requests +%d",
        what,
        suppliers.calls.getFirst().traceparent() != null,
        clientSpans(c) - spans,
        clientCount(c) - metrics);
  }

  private static long clientSpans(ConfigurableApplicationContext c) {
    return spans(c).stream()
        .filter(s -> s.getName().startsWith("http get"))
        .filter(s -> s.getKind().name().equals("CLIENT"))
        .count();
  }

  private static long clientCount(ConfigurableApplicationContext c) {
    return c.getBean(MeterRegistry.class).find("http.client.requests").timers().stream()
        .mapToLong(t -> t.count())
        .sum();
  }

  /** Tracing keeps traceId in the MDC by itself. What about our own MDC keys? */
  static void mdcAccessor(ConfigurableApplicationContext c) throws Exception {
    var tracer = c.getBean(Tracer.class);
    var registry = c.getBean(ObservationRegistry.class);
    for (var mode :
        List.of("no accessor", "accessor for key 'order'", "accessor for the whole MDC")) {
      ContextRegistry.getInstance().removeThreadLocalAccessor(Slf4jThreadLocalAccessor.KEY);
      switch (mode) {
        case "accessor for key 'order'" ->
            ContextRegistry.getInstance()
                .registerThreadLocalAccessor(new Slf4jThreadLocalAccessor("order"));
        case "accessor for the whole MDC" ->
            ContextRegistry.getInstance()
                .registerThreadLocalAccessor(new Slf4jThreadLocalAccessor());
        default -> {}
      }
      try (var one =
          Executors.newFixedThreadPool(1)) { // one reused thread, so that leftovers are visible
        var pool = ContextExecutorService.wrap(one, ContextSnapshotFactory.builder().build());
        MDC.put("order", "A1");
        var seen =
            Observation.createNotStarted("caller", registry)
                .observeChecked(() ->
                    pool.submit(() ->
                            "order="
                                + MDC.get("order")
                                + ", traceId in MDC is the current one: "
                                + tracer
                                    .currentSpan()
                                    .context()
                                    .traceId()
                                    .equals(MDC.get("traceId")))
                        .get());
        MDC.remove("order");
        result(
            "P5   %-28s in the task: %s   left in the pool thread: %s",
            mode, seen, one.submit(MDC::getCopyOfContextMap).get());
      }
    }
    ContextRegistry.getInstance().removeThreadLocalAccessor(Slf4jThreadLocalAccessor.KEY);
  }

  static void annotated(ConfigurableApplicationContext c) {
    c.getBean(App.Annotated.class).run();
    var registry = c.getBean(MeterRegistry.class);
    result(
        "P3   @Observed, management.observations.annotations.enabled=%-5s metric quote.annotated:"
            + " %-5b span 'annotated search': %b",
        c.getEnvironment().getProperty("management.observations.annotations.enabled", "not set"),
        registry.find("quote.annotated").timer() != null,
        spans(c).stream().anyMatch(s -> s.getName().equals("annotated search")));
    if (registry.find("quote.search").timer() == null) return;
    var span =
        spans(c).stream().filter(s -> s.getName().equals("quote.search")).findFirst().orElseThrow();
    result(
        "P3   span   quote.search %s",
        new TreeMap<>(
            span.getAttributes().asMap().entrySet().stream()
                .collect(
                    Collectors.toMap(e -> e.getKey().getKey(), e -> e.getValue().toString()))));
    try {
      http(c, "GET", "/actuator/prometheus")
          .lines()
          .filter(l -> l.startsWith("quote_search"))
          .forEach(l -> result("P3   metric %s", l));
      result(
          "P3   metric /actuator/metrics/quote.search %s",
          http(c, "GET", "/actuator/metrics/quote.search"));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static void cardinality(String... args) throws Exception {
    int routes = 500, urls = 300;
    try (var c = start(args)) {
      var registry = c.getBean(ObservationRegistry.class);
      for (int i = 0; i < routes; i++) {
        Observation.createNotStarted("route.high", registry)
            .highCardinalityKeyValue("route", "R" + i)
            .observe(() -> {});
        Observation.createNotStarted("route.low", registry)
            .lowCardinalityKeyValue("route", "R" + i)
            .observe(() -> {});
      }
      var scrape = http(c, "GET", "/actuator/prometheus").lines().toList();
      for (var name : List.of("route.high", "route.low")) {
        result(
            "P4   %-10s %d calls, %d routes: %3d timers, %4d lines in /actuator/prometheus",
            name,
            routes,
            routes,
            c.getBean(MeterRegistry.class).find(name).timers().size(),
            scrape.stream().filter(l -> l.startsWith(name.replace('.', '_'))).count());
      }
      uris(
          c,
          "address concatenated",
          urls,
          i -> c.getBean(RestClient.class).get().uri("/fast/search?from=R" + i));
      uris(
          c,
          "then a good template, same JVM",
          urls,
          i -> c.getBean(RestClient.class).get().uri("/fast/search?from={from}", "R" + i));
    }
    try (var c = start(args)) {
      uris(
          c,
          "only the template, fresh start",
          urls,
          i -> c.getBean(RestClient.class).get().uri("/fast/search?from={from}", "R" + i));
    }
  }

  private static void uris(
      ConfigurableApplicationContext c,
      String what,
      int n,
      java.util.function.IntFunction<RestClient.RequestHeadersSpec<?>> call) {
    var registry = c.getBean(MeterRegistry.class);
    int series = registry.find("http.client.requests").timers().size();
    long counted = clientCount(c);
    for (int i = 0; i < n; i++) call.apply(i).retrieve().toBodilessEntity();
    result(
        "P4   RestClient, %-32s %d calls: %3d new timers, %3d calls counted",
        what,
        n,
        registry.find("http.client.requests").timers().size() - series,
        clientCount(c) - counted);
  }

  /** No tracing property is set here at all. */
  static void defaults(ConfigurableApplicationContext c) throws Exception {
    var registry = c.getBean(ObservationRegistry.class);
    var client = c.getBean(RestClient.class);
    LoggerFactory.getLogger(Child.class).info("a line outside of any request");
    quote(c, Handover.CONTEXT_EXECUTOR);
    suppliers.calls.clear();
    for (int i = 0; i < 1000; i++)
      Observation.createNotStarted("sampled.call", registry)
          .observe(() -> client.get().uri("/fast/one").retrieve().toBodilessEntity());
    long sampled = suppliers.calls.stream().filter(Suppliers.Call::sampled).count(),
        withHeader = suppliers.calls.stream().filter(s -> s.traceparent() != null).count();
    var not = suppliers.calls.stream().filter(s -> !s.sampled()).findFirst().orElseThrow();
    result(
        "P7   probability %s: 1000 calls, traceparent sent %d, sampled %d, spans kept %d, metric"
            + " counted %d",
        c.getEnvironment().getProperty("management.tracing.sampling.probability", "not set"),
        withHeader,
        sampled,
        spans(c).stream().filter(s -> s.getName().equals("sampled.call")).count(),
        c.getBean(MeterRegistry.class).find("sampled.call").timer().count());
    result(
        "P7   header of a sampled call:     %s",
        suppliers.calls.stream()
            .filter(Suppliers.Call::sampled)
            .findFirst()
            .orElseThrow()
            .traceparent());
    result("P7   header of a call that is not: %s", not.traceparent());
    while (true) { // log one request that is not sampled
      boolean done =
          Observation.createNotStarted("unsampled", registry)
              .observe(() -> {
                var context = c.getBean(Tracer.class).currentSpan().context();
                if (context.sampled()) return false;
                LoggerFactory.getLogger(Child.class).info("this request is not sampled");
                return true;
              });
      if (done) break;
    }
    result(
        "extra metrics are pushed to %s although nothing was configured",
        c.getBean(OtlpConfig.class).url());
  }

  /** The names of the same signals under one semantic convention. */
  static void names(ConfigurableApplicationContext c) throws Exception {
    http(c, "POST", "/quotes?from=HKG");
    http(c, "GET", "/no-such-page");
    var convention =
        c.getEnvironment().getProperty("management.observations.conventions", "not set");
    result("P9   conventions=%s", convention);
    var registry = c.getBean(MeterRegistry.class);
    for (var prefix :
        List.of(
            "http.server",
            "http.client",
            "db.client",
            "jdbc.query",
            "jvm.memory.used",
            "jvm.thread",
            "jvm.class",
            "process.cpu",
            "system.cpu",
            "jvm.cpu",
            "quote.search"))
      registry.getMeters().stream()
          .map(Meter::getId)
          .filter(id -> id.getName().startsWith(prefix))
          .collect(
              Collectors.groupingBy(
                  Meter.Id::getName,
                  TreeMap::new,
                  Collectors.flatMapping(
                      id -> id.getTags().stream().map(Tag::getKey),
                      Collectors.toCollection(TreeSet::new))))
          .forEach((n, t) -> result("P9     metric %-36s %s", n, t));
    spans(c).stream()
        .filter(s ->
            s.getParentSpanId().equals("0000000000000000") || s.getKind().name().equals("CLIENT"))
        .map(s ->
            "%-24s %s"
                .formatted(
                    s.getName(),
                    new TreeSet<>(
                        s.getAttributes().asMap().keySet().stream()
                            .map(AttributeKey::getKey)
                            .toList())))
        .distinct()
        .forEach(l -> result("P9     span   %s", l));
  }

  static void sql(ConfigurableApplicationContext c) throws Exception {
    quote(c, Handover.CONTEXT_EXECUTOR); // warm-up
    var trace = quote(c, Handover.CONTEXT_EXECUTOR);
    result("trace %s %s %s", "SQL", trace, trace);
  }
}
