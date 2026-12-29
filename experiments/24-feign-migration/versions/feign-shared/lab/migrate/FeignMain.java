package lab.migrate;

import feign.Client;
import feign.Request;
import feign.Response;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A child JVM. One command per line on stdin, one answer "R ..." on stdout; the parent looks at the
 * requests.
 */
public class FeignMain {
  @Configuration
  @EnableAutoConfiguration
  @EnableFeignClients(
      clients = {
        FeignPeers.Peer.class,
        FeignPeers.Dynamic.class,
        FeignPeers.Signed.class,
        FeignPeers.Decoded.class,
        FeignPeers.LegacyAlpha.class,
        FeignPeers.LegacyBeta.class,
        FeignPeers.LegacyGamma.class,
        FeignPeers.Guarded.class
      })
  static class App {
    @Bean
    FeignPeers.Causes causes() {
      return new FeignPeers.Causes();
    }

    /**
     * A breaker that opens after 4 failures out of 4 instead of 50 out of 100. The time limiter
     * keeps its default.
     */
    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> small() {
      return f ->
          f.configureDefault(id ->
              new Resilience4JConfigBuilder(id)
                  .circuitBreakerConfig(
                      CircuitBreakerConfig.custom()
                          .slidingWindowSize(4)
                          .minimumNumberOfCalls(4)
                          .build())
                  .build());
    }
  }

  /** Sees the timeouts that really apply to a call. */
  @Configuration
  static class Spy {
    static volatile Request.Options last;

    @Bean
    Client client() {
      return (request, options) -> {
        last = options;
        return new Client.Default(null, null).execute(request, options);
      };
    }
  }

  static final String PREFIX = System.getProperty("feign.prefix"),
      URL = System.getProperty("peer.url"),
      DEAD = System.getProperty("dead.url");
  static final Map<String, ConfigurableApplicationContext> contexts = new HashMap<>();

  static ConfigurableApplicationContext context(String name, Class<?> extra, String... properties) {
    return contexts.computeIfAbsent(
        name,
        n ->
            new SpringApplicationBuilder(
                    extra == null ? new Class<?>[] {App.class} : new Class<?>[] {App.class, extra})
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .properties(
                    "logging.level.root=ERROR",
                    PREFIX
                        + "httpclient.enabled="
                        + (name.equals("apache") || Boolean.getBoolean("feign.apache")))
                .run(Arrays.stream(properties).map(p -> "--" + p).toArray(String[]::new)));
  }

  static <T> T client(Class<T> type) {
    return context("plain", null).getBean(type);
  }

  public static void main(String[] args) throws Exception {
    client(FeignPeers.Peer.class);
    System.out.println("R ready");
    BufferedReader in =
        new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    for (String line; (line = in.readLine()) != null; ) {
      String answer;
      try {
        answer = String.valueOf(run(line));
      } catch (Throwable e) {
        answer = "throws " + Samples.chain(e);
      }
      System.out.println("R " + answer.replace('\n', ' '));
    }
    System.exit(0);
  }

  static URI uri(String rest) {
    return URI.create(URL + rest);
  }

  static Object run(String name) throws Exception {
    FeignPeers.Peer peer = client(FeignPeers.Peer.class);
    FeignPeers.Dynamic dynamic = client(FeignPeers.Dynamic.class);
    switch (name) {
      case "search":
        return peer.search("HKG", "TPE");
      case "json":
        return peer.json(Samples.TEXT);
      case "list":
        return peer.list(Arrays.asList("x", "y", "x"));
      case "map":
        return peer.map(Samples.parameters());
      case "value":
        return peer.search(Samples.ODD, "TPE");
      case "null-param":
        return peer.search(null, "TPE");
      case "null-header":
        return peer.header(null);
      case "null-body":
        return peer.json(null);
      case "uri-append":
        return dynamic.append(uri("/base"));
      case "uri-encoded":
        return dynamic.get(uri("/a%20b/c%2Fd/%E4%B8%AD?sign=x%2By%3D&t=1%202"));
      case "uri-plus":
        return dynamic.get(uri("/plus?t=1+2"));
      case "uri-keys":
        return dynamic.get(uri("/keys?b=1&a=1&b=2&flag&empty="));
      case "uri-slash":
        return dynamic.get(uri("/slash/"));
      case "uri-param":
        return dynamic.param(uri("/param?a=1"), Samples.ODD);
      case "uri-call":
        return dynamic.call(uri("/call?a=1"), Samples.headers(), Samples.TEXT).status();
      case "fixed-headers":
        return peer.fixed("x");
      case "json-header":
        return peer.one(Samples.JSON_HEADER);
      case "braces-header":
        return peer.one("{token}");
      case "both-types":
        return peer.both(Samples.headers(), Samples.TEXT);
      case "bare":
        return peer.bare(Samples.TEXT);
      case "text":
        return peer.text("测试");
      case "xml":
        return peer.xml("<a>测试</a>");
      case "typed":
        return peer.typed("<a>测试</a>");
      case "untyped":
        return peer.untyped("测试");
      case "form":
        return peer.form("1 2", "中");
      case "item":
        return peer.item(new Samples.Item());
      case "get-consumes":
        return peer.getConsumes("1");
      case "get-body":
        return peer.getBody(Samples.TEXT);
      case "produces":
        return peer.produces();
      case "empty-post":
        return peer.empty();
      case "signed":
        return client(FeignPeers.Signed.class).signed("1 2", Samples.TEXT);
      case "alpha":
        return client(FeignPeers.LegacyAlpha.class).search("HKG", "TPE", "2027-03-01");
      case "beta":
        return client(FeignPeers.LegacyBeta.class).search("HKG", "TPE", "2027-03-01");
      case "gamma":
        return client(FeignPeers.LegacyGamma.class).call(Samples.soap()).length;

      case "404":
        return response(dynamic.response(uri("/status/404")));
      case "500":
        return response(dynamic.response(uri("/status/500")));
      case "404-entity":
        return dynamic.entity(uri("/status/404")).getStatusCode();
      case "404-typed":
        return peer.typed404();
      case "decoder":
        return client(FeignPeers.Decoded.class).rejected();
      case "stream":
        try (InputStream body = dynamic.response(uri("/stream")).body().asInputStream()) {
          return Streams.read(body);
        }
      case "endless-open":
        {
          InputStream body = dynamic.response(uri("/endless")).body().asInputStream();
          body.read();
          Streams.held = body;
          return "read one byte, not closed";
        }
      case "endless-close":
        try (Response r = dynamic.response(uri("/endless"))) {
          r.body().asInputStream().read();
          return "read one byte, closed";
        }

      case "client":
      case "client-apache":
        {
          Client c =
              context(name.equals("client") ? "plain" : "apache", null)
                  .getBeanProvider(Client.class)
                  .getIfAvailable();
          return c == null
              ? "no Client bean, so Feign's own on HttpURLConnection"
              : Samples.name(c.getClass());
        }
      case "apache-get-body":
        return context("apache", null).getBean(FeignPeers.Peer.class).getBody(Samples.TEXT);
      case "compressed":
        return context("gzip", null, PREFIX + "compression.request.enabled=true")
            .getBean(FeignPeers.Peer.class)
            .json(Samples.big());
      case "timeouts":
        return options("default");
      case "timeouts-old-key":
        return options(
            "old",
            "feign.client.config.default.connect-timeout=300",
            "feign.client.config.default.read-timeout=300");
      case "timeouts-new-key":
        return options(
            "new",
            "spring.cloud.openfeign.client.config.default.connect-timeout=300",
            "spring.cloud.openfeign.client.config.default.read-timeout=300");
      case "breaker-old-key":
        return context("breaker-old", null, "feign.circuitbreaker.enabled=true")
            .getBean(FeignPeers.Guarded.class)
            .error(uri("/status/500"));

      case "fallback-500":
        return guarded().error(uri("/status/500"));
      case "fallback-dead":
        return guarded().dead(URI.create(DEAD));
      case "fallback-late":
        return context(
                "late",
                null,
                PREFIX + "circuitbreaker.enabled=true",
                PREFIX + "client.config.default.connect-timeout=300",
                PREFIX + "client.config.default.read-timeout=300")
            .getBean(FeignPeers.Guarded.class)
            .late(uri("/slow/700"));
      case "fallback-slow":
        return guarded().slow(uri("/slow/1500"));
      case "fallback-open":
        for (int i = 0; i < 4; i++) guarded().open(uri("/status/500"));
        return guarded().open(uri("/status/500"));
      case "breakers":
        {
          TreeSet<String> names = new TreeSet<>();
          for (CircuitBreaker b :
              contexts
                  .get("breaker")
                  .getBean(Resilience4JCircuitBreakerFactory.class)
                  .getCircuitBreakerRegistry()
                  .getAllCircuitBreakers()) names.add(b.getName());
          return names;
        }
      default:
        throw new IllegalArgumentException(name);
    }
  }

  static FeignPeers.Guarded guarded() {
    return context(
            "breaker",
            null,
            PREFIX + "circuitbreaker.enabled=true",
            PREFIX + "client.config.default.connect-timeout=300",
            PREFIX + "client.config.default.read-timeout=5000")
        .getBean(FeignPeers.Guarded.class);
  }

  static String response(Response r) throws Exception {
    try (Response closed = r) {
      return "returns status "
          + r.status()
          + ", body "
          + new String(r.body().asInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  static String options(String name, String... properties) {
    context(name, Spy.class, properties).getBean(FeignPeers.Peer.class).search("HKG", "TPE");
    return "connect "
        + Spy.last.connectTimeoutMillis()
        + " ms, read "
        + Spy.last.readTimeoutMillis()
        + " ms";
  }
}
