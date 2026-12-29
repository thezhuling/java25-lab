package lab.api.current;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import lab.api.shared.Raw;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ApiVersionInserter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.filter.OncePerRequestFilter;

/** The same two versions, with the version in four different places. */
class Placements {
  static final String KEY = "--spring.mvc.apiversion.use.";
  static volatile String received;

  @RestController
  static class Api {
    @GetMapping(
        path = {"/quote", "/{version}/quote"},
        version = "1.0")
    ResponseEntity<Map<String, String>> v1() {
      return answer("v1");
    }

    @GetMapping(
        path = {"/quote", "/{version}/quote"},
        version = "2.0")
    ResponseEntity<Map<String, String>> v2() {
      return answer("v2");
    }

    static ResponseEntity<Map<String, String>> answer(String version) {
      return ResponseEntity.ok()
          .cacheControl(CacheControl.maxAge(Duration.ofMinutes(1)))
          .body(Map.of("quote", version));
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class App {
    @Bean
    OncePerRequestFilter recorder() {
      return filter((q, r) ->
          received =
              q.getRequestURI()
                  + (q.getQueryString() == null ? "" : "?" + q.getQueryString())
                  + "  X-API-Version: "
                  + q.getHeader("X-API-Version")
                  + "  Accept: "
                  + q.getHeader("Accept")
                  + "  Content-Type: "
                  + q.getHeader("Content-Type"));
    }

    @Bean
    @ConditionalOnBooleanProperty("vary")
    OncePerRequestFilter vary() {
      return filter((_, r) -> r.addHeader("Vary", "X-API-Version"));
    }

    interface Step {
      void on(HttpServletRequest request, HttpServletResponse response);
    }

    static OncePerRequestFilter filter(Step step) {
      return new OncePerRequestFilter() {
        @Override
        protected void doFilterInternal(
            HttpServletRequest q, HttpServletResponse r, FilterChain chain)
            throws ServletException, IOException {
          step.on(q, r);
          chain.doFilter(q, r);
        }
      };
    }
  }

  record Placement(String name, String property, ApiVersionInserter inserter) {}

  /** Puts the version into Accept, the place where a GET says what it wants back. */
  static final ApiVersionInserter ACCEPT =
      new ApiVersionInserter() {
        @Override
        public void insertVersion(Object version, HttpHeaders headers) {
          headers.setAccept(
              List.of(
                  new MediaType(
                      MediaType.APPLICATION_JSON, Map.of("version", version.toString()))));
        }
      };

  static void run() throws Exception {
    var all =
        List.of(
            new Placement(
                "header",
                KEY + "header=X-API-Version",
                ApiVersionInserter.useHeader("X-API-Version")),
            new Placement(
                "query parameter",
                KEY + "query-parameter=v",
                ApiVersionInserter.useQueryParam("v")),
            new Placement(
                "path segment", KEY + "path-segment=0", ApiVersionInserter.usePathSegment(0)),
            new Placement(
                "media type",
                KEY + "media-type-parameter[application/json]=version",
                ApiVersionInserter.useMediaTypeParam("version")),
            new Placement(
                "media type, own inserter",
                KEY + "media-type-parameter[application/json]=version",
                ACCEPT));

    System.out.println(
        "\n"
            + "RestClient with an ApiVersionInserter: GET /quote with apiVersion(\"2.0\"), and what"
            + " the server received");
    for (var p : all)
      try (var s = NewSide.start(App.class, p.property)) {
        var client = RestClient.builder().baseUrl(s.url()).apiVersionInserter(p.inserter).build();
        String result;
        try {
          result =
              client
                  .get()
                  .uri("/quote")
                  .accept(MediaType.APPLICATION_JSON)
                  .apiVersion("2.0")
                  .retrieve()
                  .body(String.class);
        } catch (RestClientResponseException e) {
          result =
              e.getStatusCode()
                  + " "
                  + e.getResponseBodyAsString().replaceAll("\"timestamp\":\"[^\"]*\"", "...");
        }
        System.out.printf("P4 %-25s %s%n      %s%n", p.name, result, received);
      }

    System.out.println(
        "\n"
            + "behind a cache that follows Cache-Control and Vary: first a client asks for 1.0,"
            + " then another one for 2.0");
    System.out.println("   (a small cache in this program, it stands for any shared HTTP cache)");
    for (var p : all) if (p != all.get(3)) cached(p.name, p, false);
    cached("header + Vary by hand", all.getFirst(), true);
  }

  static void cached(String name, Placement p, boolean vary) throws Exception {
    try (var s = NewSide.start(App.class, p.property, "--vary=" + vary)) {
      var cache = new Cache(s.port());
      var got = new ArrayList<String>();
      String varied = null;
      for (var version : List.of("1.0", "2.0")) {
        var headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        p.inserter.insertVersion(version, headers);
        var uri = p.inserter.insertVersion(version, URI.create("/quote"));
        var lines =
            headers.toSingleValueMap().entrySet().stream()
                .map(h -> h.getKey() + ": " + h.getValue())
                .toArray(String[]::new);
        var r = cache.get(uri.toString(), lines);
        varied = r.headers.get("Vary");
        got.add(version + " -> " + r.body);
      }
      var tags = new TreeSet<String>();
      for (var m : s.context().getBean(MeterRegistry.class).find("http.server.requests").timers())
        tags.add(m.getId().getTag("uri"));
      System.out.printf(
          "P5 %-25s %-56s Vary: %-14s in the request line: %-28s metric uri: %s%n",
          name, got, varied, cache.log, tags);
    }
  }

  /**
   * Key is the URL, plus the request headers that the stored response names in Vary (RFC 9111,
   * section 4.1).
   */
  static class Cache {
    final int port;
    final Map<String, List<Entry>> stored = new LinkedHashMap<>();
    final List<String> log = new ArrayList<>();

    record Entry(Raw response, List<String> request) {}

    Cache(int port) {
      this.port = port;
    }

    Raw get(String uri, String... headers) throws IOException {
      log.add(uri);
      var request = List.of(headers);
      for (var e : stored.getOrDefault(uri, List.of())) {
        var vary = e.response.headers.getOrDefault("Vary", "");
        if (vary.isEmpty() || value(vary, request).equals(value(vary, e.request)))
          return e.response;
      }
      var r = Raw.send(port, "GET", uri, headers);
      if (r.headers.getOrDefault("Cache-Control", "").contains("max-age"))
        stored.computeIfAbsent(uri, _ -> new ArrayList<>()).add(new Entry(r, request));
      return r;
    }

    static String value(String header, List<String> request) {
      return request.stream()
          .filter(l -> l.toLowerCase().startsWith(header.toLowerCase() + ":"))
          .findFirst()
          .orElse("");
    }
  }
}
