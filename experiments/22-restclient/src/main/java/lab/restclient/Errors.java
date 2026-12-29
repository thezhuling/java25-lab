package lab.restclient;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;

/**
 * What happens with a 4xx or 5xx, and what an interceptor sees. JDK client: Apache would repeat a
 * 503 by itself.
 */
class Errors {
  record Quote(String id, Integer price) {}

  static void run() throws Exception {
    var calls = new AtomicInteger();
    try (var peer = new Peer()) {
      peer.http.createContext(
          "/missing",
          x -> {
            calls.incrementAndGet();
            Peer.answer(x, 404, "application/json", "{\"code\":\"NOT_FOUND\"}");
          });
      peer.http.createContext(
          "/busy",
          x -> {
            calls.incrementAndGet();
            Peer.answer(x, 503, "application/json", "{\"code\":\"BUSY\"}");
          });
      var builder =
          RestClient.builder().requestFactory(ClientHttpRequestFactoryBuilder.jdk().build());
      var client = builder.clone().build();

      var spec = client.get().uri(peer.url("/missing")).retrieve();
      Peer.sleep(200);
      System.out.print("P9 after retrieve(): " + calls + " requests sent");
      try {
        spec.toBodilessEntity();
      } catch (RuntimeException e) {
        /* 404 */
      }
      System.out.println(", after toBodilessEntity(): " + calls);

      for (var path : new String[] {"/missing", "/busy"}) {
        try {
          client.get().uri(peer.url(path)).retrieve().body(Quote.class);
        } catch (RuntimeException e) {
          System.out.println(
              "P9 retrieve() " + path + ": " + e.getClass().getName() + ": " + e.getMessage());
        }
      }
      var handled = new AtomicInteger();
      var lenient =
          builder
              .clone()
              .defaultStatusHandler(
                  HttpStatusCode::isError, (request, response) -> handled.incrementAndGet())
              .build();
      System.out.println(
          "P9 exchange() /missing: "
              + lenient
                  .get()
                  .uri(peer.url("/missing"))
                  .exchange((request, response) -> response.getStatusCode())
              + ", no exception, the default handler ran "
              + handled.getAndSet(0)
              + " times");
      System.out.println(
          "P9 a default handler that throws nothing, retrieve() /missing: body is "
              + lenient.get().uri(peer.url("/missing")).retrieve().body(Quote.class)
              + ", the handler ran "
              + handled
              + " times");

      var timed =
          builder
              .clone()
              .requestInterceptor((request, body, execution) -> {
                long t = System.nanoTime();
                var response = execution.execute(request, body);
                System.out.printf(
                    "P9 interceptor, %s: status %s, no exception, %d ms%n",
                    request.getURI().getPath(),
                    response.getStatusCode(),
                    (System.nanoTime() - t) / 1_000_000);
                return response;
              })
              .build();
      try {
        timed.get().uri(peer.url("/missing")).retrieve().body(String.class);
      } catch (RuntimeException e) {
        System.out.println("P9 the caller then gets " + e.getClass().getSimpleName());
      }
      long t = System.nanoTime();
      timed.get().uri(peer.url("/drip")).retrieve().body(String.class);
      System.out.printf(
          "P9 the caller of /drip needed %d ms%n", (System.nanoTime() - t) / 1_000_000);
    }
  }
}
