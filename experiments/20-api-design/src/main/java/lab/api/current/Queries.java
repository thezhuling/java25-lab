package lab.api.current;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import lab.api.shared.Raw;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

class Queries {
  record Search(String from, List<String> airlines) {}

  @RestController
  static class Api {
    @RequestMapping(
        path = "/search",
        method = RequestMethod.QUERY,
        consumes = MediaType.APPLICATION_JSON_VALUE)
    String search(@RequestBody Search s) {
      return "found " + s.from + " " + s.airlines;
    }

    @RequestMapping(path = "/form", method = RequestMethod.QUERY)
    String form(@RequestParam String from) {
      return "found " + from;
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class App {}

  static void run() throws Exception {
    System.out.println("\n=== QUERY");
    String json = "Content-Type: application/json",
        body = "{\"from\":\"HKG\",\"airlines\":[\"XA\",\"XB\"]}";
    try (var s = NewSide.start(App.class)) {
      row(s, "QUERY", "/search", json, "body: " + body);
      row(s, "QUERY", "/search", "Content-Type: text/plain", "body: x");
      row(s, "QUERY", "/form", "Content-Type: application/x-www-form-urlencoded", "body: from=HKG");
      for (var method : List.of("GET", "POST", "HEAD", "OPTIONS"))
        row(
            s,
            method,
            "/search",
            method.equals("POST") ? new String[] {json, "body: " + body} : new String[0]);

      System.out.println("clients");
      client(
          "JDK HttpClient",
          () ->
              HttpClient.newHttpClient()
                  .send(
                      HttpRequest.newBuilder(URI.create(s.url() + "/search"))
                          .header("Content-Type", "application/json")
                          .method("QUERY", HttpRequest.BodyPublishers.ofString(body))
                          .build(),
                      HttpResponse.BodyHandlers.ofString())
                  .body());
      client("RestClient.create()", () -> query(RestClient.create(s.url())));
      client(
          "RestClient.Builder from Boot",
          () -> query(s.context().getBean(RestClient.Builder.class).baseUrl(s.url()).build()));
      client(
          "RestClient on HttpURLConnection",
          () ->
              query(
                  RestClient.builder()
                      .baseUrl(s.url())
                      .requestFactory(new SimpleClientHttpRequestFactory())
                      .build()));

      var methods = new TreeSet<String>();
      for (var m : s.context().getBean(MeterRegistry.class).find("http.server.requests").timers())
        methods.add(m.getId().getTag("method"));
      System.out.println("-- values of the method tag in http.server.requests: " + methods);
    }

    System.out.println(
        "the server reads the request and closes the connection without an answer: how often does"
            + " it get the request?");
    for (var method : List.of(HttpMethod.GET, HttpMethod.QUERY, HttpMethod.POST))
      System.out.printf(
          "P9 %-6s first use of a connection: %d, reused connection: %d%n",
          method, dropped(method, false), dropped(method, true));
  }

  static void row(NewSide.Server s, String method, String path, String... extra) throws Exception {
    var r = Raw.send(s.port(), method, path, extra);
    System.out.printf(
        "P9 %-8s%-8s %d %-28s Allow: %-20s Accept-Query: %s%n",
        method,
        path,
        r.status,
        r.status == 200 ? r.body : "",
        r.headers.get("Allow"),
        r.headers.get("Accept-Query"));
  }

  interface Call {
    String send() throws Exception;
  }

  static void client(String name, Call call) {
    String result;
    try {
      result = call.send();
    } catch (Exception e) {
      result = e.getClass().getSimpleName() + ": " + e.getMessage();
    }
    System.out.printf("P9 %-32s %s%n", name, result);
  }

  static String query(RestClient client) {
    return client
        .method(HttpMethod.QUERY)
        .uri("/search")
        .contentType(MediaType.APPLICATION_JSON)
        .body(new Search("HKG", List.of("XA", "XB")))
        .retrieve()
        .body(String.class);
  }

  /** Requests that arrive after the optional first, answered one. */
  static int dropped(HttpMethod method, boolean reused) throws Exception {
    var arrived = new AtomicInteger();
    try (var server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
      Thread.ofVirtual()
          .start(() -> {
            boolean answerNext = reused;
            try {
              while (true)
                try (var socket = server.accept()) {
                  var in = socket.getInputStream();
                  while (true) {
                    var head = new StringBuilder();
                    for (int c; head.indexOf("\r\n\r\n") < 0 && (c = in.read()) >= 0; )
                      head.append((char) c);
                    if (head.isEmpty()) break;
                    if (head.indexOf("ontent-") >= 0
                        && !head.toString().toLowerCase().contains("content-length: 0"))
                      in.readNBytes(2);
                    if (!answerNext) {
                      arrived.incrementAndGet();
                      break;
                    }
                    answerNext = false;
                    socket
                        .getOutputStream()
                        .write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes());
                  }
                }
            } catch (java.io.IOException e) {
              /* closed at the end */
            }
          });
      var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
      var client =
          RestClient.builder()
              .requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(http))
              .build();
      for (int i = reused ? 0 : 1; i < 2; i++) {
        var spec = client.method(method).uri("http://127.0.0.1:" + server.getLocalPort() + "/");
        if (method != HttpMethod.GET) spec.contentType(MediaType.TEXT_PLAIN).body("ab");
        try {
          spec.retrieve().toBodilessEntity();
        } catch (Exception e) {
          /* expected */
        }
      }
    }
    return arrived.get();
  }
}
