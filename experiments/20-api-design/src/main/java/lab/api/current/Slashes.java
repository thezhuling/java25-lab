package lab.api.current;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.filter.UrlHandlerFilter;

/** Ways to keep old callers with a trailing slash alive on 4.2.1. */
class Slashes {
  static final Map<String, AtomicInteger> callers = new ConcurrentHashMap<>();

  @RestController
  static class Api {
    @GetMapping("/quotes/{id}")
    String quote(@PathVariable long id) {
      return "quote " + id;
    }

    @PostMapping("/quotes")
    String search(@RequestBody String body) {
      return "search " + body;
    }

    @GetMapping("/mapped/with/slash/")
    String slash() {
      return "declared with a slash";
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class Plain {}

  @EnableAutoConfiguration
  @Import(Api.class)
  static class Wrap {
    @Bean
    UrlHandlerFilter slash() {
      return UrlHandlerFilter.trailingSlashHandler("/**")
          .intercept(q ->
              callers
                  .computeIfAbsent(
                      q.getHeader("User-Agent") + " " + q.getMethod() + " " + q.getRequestURI(),
                      _ -> new AtomicInteger())
                  .incrementAndGet())
          .wrapRequest()
          .build();
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class R308 {
    @Bean
    UrlHandlerFilter slash() {
      return UrlHandlerFilter.trailingSlashHandler("/**")
          .redirect(HttpStatus.PERMANENT_REDIRECT)
          .build();
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class R301 {
    @Bean
    UrlHandlerFilter slash() {
      return UrlHandlerFilter.trailingSlashHandler("/**")
          .redirect(HttpStatus.MOVED_PERMANENTLY)
          .build();
    }
  }

  static void run() throws Exception {
    System.out.println("\nkeeping the trailing slash alive on 4.2.1 with UrlHandlerFilter");
    System.out.printf(
        "   %-12s %-28s %-28s %-28s %s%n",
        "", "no filter", "wrapRequest", "redirect 308", "redirect 301");
    try (var plain = NewSide.start(Plain.class);
        var wrap = NewSide.start(Wrap.class);
        var r308 = NewSide.start(R308.class);
        var r301 = NewSide.start(R301.class)) {
      var servers = new NewSide.Server[] {plain, wrap, r308, r301};
      for (var client : Client.values())
        for (var method : new String[] {"GET", "POST"}) {
          System.out.printf("P7 %-32s %-5s", client.name, method);
          for (var s : servers) System.out.printf(" %-26s", client.call(s, method));
          System.out.println();
        }
      System.out.print("P7 " + "%-38s".formatted("GET /mapped/with/slash/"));
      for (var s : servers) {
        var r = s.get("/mapped/with/slash/");
        System.out.printf(
            " %-26s",
            r.status + " " + r.headers.getOrDefault("Location", r.status == 200 ? r.body : ""));
      }
      System.out.println();
    }
    System.out.println(
        "   who still sends a slash, counted by intercept(): " + new java.util.TreeMap<>(callers));
  }

  enum Client {
    JDK("JDK HttpClient, defaults") {
      String send(String method, URI uri) throws Exception {
        var request =
            HttpRequest.newBuilder(uri)
                .header("User-Agent", name())
                .header("Content-Type", "text/plain")
                .method(
                    method,
                    method.equals("GET")
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString("HKG"));
        var r =
            HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + " " + (r.statusCode() == 200 ? r.body() : "");
      }
    },
    URL_CONNECTION("HttpURLConnection, defaults") {
      String send(String method, URI uri) throws Exception {
        var c = (HttpURLConnection) uri.toURL().openConnection();
        c.setRequestProperty("User-Agent", name());
        c.setRequestProperty("Content-Type", "text/plain");
        c.setRequestMethod(method);
        if (method.equals("POST")) {
          c.setDoOutput(true);
          c.getOutputStream().write("HKG".getBytes());
        }
        return c.getResponseCode()
            + " "
            + (c.getResponseCode() == 200 ? new String(c.getInputStream().readAllBytes()) : "");
      }
    },
    REST_CLIENT("RestClient.create()") {
      String send(String method, URI uri) {
        return rest(RestClient.create(), name(), method, uri);
      }
    },
    REST_CLIENT_SIMPLE("RestClient on HttpURLConnection") {
      String send(String method, URI uri) {
        return rest(
            RestClient.builder().requestFactory(new SimpleClientHttpRequestFactory()).build(),
            name(),
            method,
            uri);
      }
    },
    BOOT("RestClient.Builder from Boot") {
      String send(String method, URI uri) {
        return rest(
            server.context().getBean(RestClient.Builder.class).build(), name(), method, uri);
      }
    };

    final String name;
    static NewSide.Server server;

    Client(String name) {
      this.name = name;
    }

    abstract String send(String method, URI uri) throws Exception;

    String call(NewSide.Server s, String method) throws Exception {
      server = s;
      return send(method, URI.create(s.url() + (method.equals("GET") ? "/quotes/1/" : "/quotes/")));
    }

    static String rest(RestClient client, String name, String method, URI uri) {
      try {
        var spec =
            method.equals("GET")
                ? client.get().uri(uri).header("User-Agent", name)
                : client
                    .post()
                    .uri(uri)
                    .header("User-Agent", name)
                    .header("Content-Type", "text/plain")
                    .body("HKG");
        var r = spec.retrieve().toEntity(String.class);
        return r.getStatusCode().value()
            + " "
            + (r.getStatusCode().value() == 200 ? r.getBody() : "no exception");
      } catch (RestClientResponseException e) {
        return e.getStatusCode().value() + " exception";
      }
    }
  }
}
