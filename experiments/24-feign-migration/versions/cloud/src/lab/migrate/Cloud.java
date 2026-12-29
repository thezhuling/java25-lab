package lab.migrate;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.cloud.client.circuitbreaker.httpservice.HttpServiceFallback;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * HTTP services with Spring Cloud LoadBalancer and CircuitBreaker, no Feign on the classpath.
 * Prints its lines itself.
 */
public class Cloud {
  interface Quotes {
    @GetExchange("/quotes")
    String get();

    @PostExchange("/quotes")
    String post();

    @GetExchange
    String at(URI uri);

    @GetExchange("/status/{status}")
    String status(@PathVariable("status") int status);

    @GetExchange("/slow/{ms}")
    String slow(@PathVariable("ms") int ms);

    @GetExchange("/quotes")
    String search(@RequestParam("from") String from);
  }

  interface Other {
    @GetExchange("/other")
    String other();
  }

  interface Retried {
    @Retryable(maxRetries = 2, delay = 10)
    @GetExchange("/status/{status}")
    String status(@PathVariable("status") int status);
  }

  @HttpExchange("${annotation.url:http://unused}")
  interface InAnnotation {
    @GetExchange("/quotes")
    String get();
  }

  @Configuration
  @EnableAutoConfiguration
  @EnableResilientMethods
  @ImportHttpServices(
      group = "quotes",
      types = {Quotes.class, Other.class, Retried.class})
  static class App {
    @Bean
    ClientHttpRequestFactoryBuilder<?> jdk() {
      return ClientHttpRequestFactoryBuilder.jdk()
          .withHttpClientCustomizer(
              b -> b.version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY));
    }

    @Bean
    RestClientHttpServiceGroupConfigurer threads() {
      return groups ->
          groups.forEachClient((g, b) ->
              b.requestInterceptor((request, body, next) -> {
                sender = Thread.currentThread().getName();
                return next.execute(request, body);
              }));
    }
  }

  @Configuration
  @ImportHttpServices(group = "annotated", types = InAnnotation.class)
  static class AnnotatedApp {}

  /** Sets the address the way lesson 23 does it for modern: in code. */
  @Configuration
  static class InCode {
    @Bean
    RestClientHttpServiceGroupConfigurer address(
        @org.springframework.beans.factory.annotation.Value("${code.url}") String url) {
      return groups -> groups.filterByName("quotes").forEachClient((g, b) -> b.baseUrl(url));
    }
  }

  /** Opens after 4 failures out of 4. The time limiter keeps its default. */
  @Configuration
  static class SmallBreaker {
    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> small() {
      return f ->
          f.configureDefault(id ->
              new org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder(
                      id)
                  .circuitBreakerConfig(
                      CircuitBreakerConfig.custom()
                          .slidingWindowSize(4)
                          .minimumNumberOfCalls(4)
                          .build())
                  .build());
    }
  }

  @Configuration
  @HttpServiceFallback(Causes.class)
  static class WithFallback {}

  public static class Causes {
    public String get(Throwable cause) {
      return "fallback got " + Samples.chain(cause);
    }

    public String at(Throwable cause, URI uri) {
      return "fallback got " + Samples.chain(cause);
    }

    public String status(Throwable cause, int status) {
      return "fallback got " + Samples.chain(cause);
    }

    public String slow(Throwable cause, int ms) {
      return "fallback got " + Samples.chain(cause);
    }

    public String search(Throwable cause, String from) {
      return "fallback got " + Samples.chain(cause);
    }
  }

  /**
   * One method with the cause, one without, for the same call; and a second class for one group
   * only.
   */
  public static class Both {
    public String status(int status) {
      return "the method without Throwable";
    }

    public String status(Throwable cause, int status) {
      return "the method with Throwable";
    }
  }

  public static class OnlyOther {
    public String other() {
      return "other";
    }
  }

  @Configuration
  @HttpServiceFallback(Both.class)
  static class WithBoth {}

  @Configuration
  @HttpServiceFallback(Causes.class)
  @HttpServiceFallback(value = OnlyOther.class, service = Other.class, group = "quotes")
  static class GroupAndGlobal {}

  static volatile String sender;

  static ConfigurableApplicationContext start(List<Class<?>> config, String... properties) {
    var all = new ArrayList<Class<?>>(List.of(App.class));
    all.addAll(config);
    return new SpringApplicationBuilder(all.toArray(Class[]::new))
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .properties("logging.level.root=ERROR")
        .run(List.of(properties).stream().map(p -> "--" + p).toArray(String[]::new));
  }

  /** Without the breaker, so that only the balancer is under test. */
  static ConfigurableApplicationContext unguarded(List<Class<?>> config, String... properties) {
    return start(
        config, with(properties, "spring.cloud.circuitbreaker.http-services.enabled=false"));
  }

  static String attempt(Callable<?> call) {
    try {
      return "ok " + call.call();
    } catch (Exception e) {
      return "throws " + Samples.chain(e);
    }
  }

  static void line(String id, String what, Object seen) {
    System.out.printf("%-3s %-55s %s%n", id, what, seen);
  }

  static String instances(String service, Recorder... all) {
    var s = new StringBuilder();
    for (int i = 0; i < all.length; i++)
      s.append(i == 0 ? "" : ";")
          .append("spring.cloud.discovery.client.simple.instances.")
          .append(service)
          .append("[")
          .append(i)
          .append("].uri=")
          .append(all[i].url());
    return s.toString();
  }

  public static void main(String[] args) throws Exception {
    if (args[0].equals("spring-retry")) {
      oneDown("spring-retry on the classpath");
      System.exit(0);
    }
    balancing();
    oneDown("no spring-retry");
    breaker();
    System.exit(0);
  }

  static void balancing() throws Exception {
    try (var one = new Recorder();
        var two = new Recorder()) {
      var list = instances("quotes", one, two).split(";");
      try (var app = unguarded(List.of(), list)) {
        var quotes = app.getBean(Quotes.class);
        var order = new StringBuilder();
        for (int i = 0; i < 6; i++) {
          int before = one.requests.size();
          quotes.get();
          order.append(one.requests.size() > before ? "1 " : "2 ");
        }
        line("P8", "no base-url, two instances, six calls went to", order);
        line(
            "P8",
            "    Host header the instance sees",
            one.requests.getFirst().all("Host").getFirst().equals("127.0.0.1:" + one.port())
                ? "its own address"
                : one.requests.getFirst().all("Host"));
        line(
            "P8",
            "    URI parameter with a real address, no base-url",
            attempt(() -> quotes.at(URI.create(one.url() + "/direct"))));
      }
      try (var app = unguarded(List.of())) {
        line("P8", "no base-url, no instances", attempt(app.getBean(Quotes.class)::get));
      }
      try (var app =
          unguarded(List.of(), "spring.http.serviceclient.quote.base-url=" + one.url())) {
        line("P8", "base-url under a misspelt group name", attempt(app.getBean(Quotes.class)::get));
      }
      try (var app =
          unguarded(List.of(), "spring.http.serviceclient.quotes.base-url=" + one.url())) {
        line("P8", "base-url is a real address", attempt(app.getBean(Quotes.class)::get));
        line(
            "P8",
            "    URI parameter with a real address",
            attempt(() -> app.getBean(Quotes.class).at(URI.create(two.url() + "/direct"))));
      }
      try (var app =
          unguarded(
              List.of(), with(list, "spring.http.serviceclient.quotes.base-url=http://quotes"))) {
        line("P8", "base-url: http://quotes", attempt(app.getBean(Quotes.class)::get));
      }
      try (var app =
          unguarded(
              List.of(), with(list, "spring.http.serviceclient.quotes.base-url=lb://quotes"))) {
        line("P8", "base-url: lb://quotes", attempt(app.getBean(Quotes.class)::get));
      }
      try (var app = unguarded(List.of(InCode.class), "code.url=" + one.url())) {
        line("P8", "address set in a group configurer", attempt(app.getBean(Quotes.class)::get));
      }
      try (var app =
          unguarded(
              List.of(InCode.class),
              "code.url=" + one.url(),
              "spring.cloud.loadbalancer.enabled=false")) {
        line(
            "P8",
            "    with spring.cloud.loadbalancer.enabled=false",
            attempt(app.getBean(Quotes.class)::get));
      }
      try (var app = unguarded(List.of(AnnotatedApp.class), "annotation.url=" + one.url())) {
        line("P8", "address in @HttpExchange(url)", attempt(app.getBean(InAnnotation.class)::get));
      }
      try (var app = unguarded(List.of())) {
        line(
            "P8",
            "injected RestClient.Builder, real address",
            attempt(() ->
                app.getBean(RestClient.Builder.class)
                    .build()
                    .get()
                    .uri(one.url() + "/plain")
                    .retrieve()
                    .body(String.class)));
      }
    }
  }

  static String[] with(String[] all, String more) {
    var list = new ArrayList<>(List.of(all));
    list.add(more);
    return list.toArray(String[]::new);
  }

  static void oneDown(String what) throws Exception {
    var one = new Recorder();
    try (var two = new Recorder();
        var app = unguarded(List.of(), instances("quotes", one, two).split(";"))) {
      var quotes = app.getBean(Quotes.class);
      quotes.get();
      one.close();
      for (var method : List.of("GET", "POST")) {
        var seen = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < 6; i++)
          seen.merge(
              attempt(() -> method.equals("GET") ? quotes.get() : quotes.post())
                  .replaceAll(":\\d+/", ":port/"),
              1,
              Integer::sum);
        line("P8", "one of two stopped, six " + method + ", " + what, seen);
      }
    }
  }

  static void breaker() throws Exception {
    try (var peer = new Recorder()) {
      var url = "spring.http.serviceclient.quotes.base-url=" + peer.url();
      try (var app =
          start(
              List.of(WithFallback.class, SmallBreaker.class),
              url,
              "spring.http.serviceclient.quotes.read-timeout=5s")) {
        var quotes = app.getBean(Quotes.class);
        line("P7", "@HttpServiceFallback, 500", quotes.status(500));
        line(
            "P7",
            "@HttpServiceFallback, connection refused",
            quotes.at(URI.create("http://127.0.0.1:" + Recorder.freePort() + "/")));
        quotes.status(500);
        quotes.status(500);
        int before = peer.requests.size();
        line("P7", "@HttpServiceFallback, breaker open", quotes.status(200));
        line("P9", "    requests sent while it was open", peer.requests.size() - before);
        line(
            "P9",
            "    another interface of the group, never failed",
            attempt(app.getBean(Other.class)::other));
        line(
            "P9",
            "    null for a required parameter, fallback exists",
            attempt(() -> quotes.search(null)));
        line(
            "P9",
            "    breakers",
            app
                .getBean(Resilience4JCircuitBreakerFactory.class)
                .getCircuitBreakerRegistry()
                .getAllCircuitBreakers()
                .stream()
                .map(b -> b.getName() + " " + b.getState())
                .toList());
      }
      try (var app = start(List.of(SmallBreaker.class), url)) {
        var quotes = app.getBean(Quotes.class);
        for (int i = 0; i < 4; i++) attempt(() -> quotes.status(404));
        line("P9", "four times 404, no fallback; then the fifth call", attempt(quotes::get));
      }
      try (var app = start(List.of(), url)) {
        line("P7", "no fallback, 500", attempt(() -> app.getBean(Quotes.class).status(500)));
      }
      try (var app =
          start(List.of(), url, "spring.cloud.circuitbreaker.http-services.enabled=false")) {
        line(
            "P7",
            "http-services.enabled=false, 500",
            attempt(() -> app.getBean(Quotes.class).status(500)));
      }

      slow("defaults", url);
      slow(
          "disable-time-limiter=true",
          url,
          "spring.cloud.circuitbreaker.resilience4j.disable-time-limiter=true");
      slow(
          "disable-thread-pool=true",
          url,
          "spring.cloud.circuitbreaker.resilience4j.disable-thread-pool=true");

      try (var app = start(List.of(WithBoth.class), url)) {
        line("P7", "fallback class has both methods", app.getBean(Quotes.class).status(500));
      }
      try (var app = start(List.of(GroupAndGlobal.class), url)) {
        line(
            "P7",
            "global fallback, and one for another service of the group",
            attempt(() -> app.getBean(Quotes.class).status(500)));
      }

      for (var config : List.<List<Class<?>>>of(List.of(), List.of(RetriedFallback.class)))
        try (var app = start(config, url)) {
          int before = peer.requests.size();
          var seen = attempt(() -> app.getBean(Retried.class).status(500));
          line(
              "P9",
              "@Retryable(2) on the interface, "
                  + (config.isEmpty() ? "no fallback" : "with fallback"),
              (peer.requests.size() - before) + " requests, " + seen);
        }
      try (var app = start(List.of(SmallBreaker.class), url)) {
        int before = peer.requests.size();
        attempt(() -> app.getBean(Retried.class).status(500));
        attempt(() -> app.getBean(Retried.class).status(500));
        line(
            "P9",
            "    two such calls, breaker opens after 4 failures",
            (peer.requests.size() - before) + " requests");
      }
    }
  }

  public static class RetriedCauses {
    public String status(Throwable cause, int status) {
      return "fallback";
    }
  }

  @Configuration
  @HttpServiceFallback(RetriedCauses.class)
  static class RetriedFallback {}

  /** The peer needs 1.5 seconds, the read timeout is 5. */
  static void slow(String what, String... properties) {
    try (var app =
        start(
            List.of(WithFallback.class),
            with(properties, "spring.http.serviceclient.quotes.read-timeout=5s"))) {
      var quotes = app.getBean(Quotes.class);
      quotes.get();
      var thread =
          sender.equals(Thread.currentThread().getName())
              ? "the caller's thread"
              : "another thread, " + sender;
      long t = System.nanoTime();
      var seen = quotes.slow(1500);
      long ms = (System.nanoTime() - t) / 1_000_000;
      line("P9", what + ": sent by", thread);
      line("P9", "    1.5 s, after about " + Math.round(ms / 500.0) / 2.0 + " s", seen);
      line("P7", "    500", quotes.status(500));
    }
  }
}
