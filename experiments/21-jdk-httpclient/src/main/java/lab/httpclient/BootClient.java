package lab.httpclient;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * An application that calls a service with the RestClient.Builder of Boot. It never says which HTTP
 * library to use.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
class BootClient {
  public static void main(String[] args) throws Exception {
    var app = new SpringApplicationBuilder(BootClient.class).web(WebApplicationType.NONE);
    // the class is only loaded when it is wanted: without httpclient5 it cannot be
    if (Integer.getInteger("lab.route") != null) app.sources(PoolSize.class);
    var context = app.run(args);
    var client =
        context
            .getBean(RestClient.Builder.class)
            .baseUrl("http://127.0.0.1:" + System.getProperty("lab.port"))
            .build();
    Proc.serve(
        "factory=" + context.getBean(ClientHttpRequestFactory.class).getClass().getSimpleName(),
        words -> {
          int threads = Integer.parseInt(words[0]),
              calls = Integer.parseInt(words[1]),
              ms = Integer.parseInt(words[2]);
          var failed = new AtomicInteger();
          var latencies = new ConcurrentLinkedQueue<Long>();
          long us =
              Raw.together(
                  threads,
                  calls,
                  () -> {
                    long t = System.nanoTime();
                    try {
                      client.get().uri("/wait?ms={ms}", ms).retrieve().body(String.class);
                    } catch (RuntimeException e) {
                      failed.incrementAndGet();
                    }
                    return latencies.add((System.nanoTime() - t) / 1000);
                  });
          var sorted = latencies.stream().sorted().toList();
          return "us=%d|failed=%d|p50=%d|max=%d"
              .formatted(us, failed.get(), sorted.get(sorted.size() / 2), sorted.getLast());
        });
  }
}
