package lab.restclient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Child JVM: calls with the RestClient.Builder of Boot, configured by the properties on its command
 * line.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
class Caller {
  public static void main(String[] args) throws Exception {
    var app = new SpringApplicationBuilder(Caller.class).web(WebApplicationType.NONE);
    if (Long.getLong("lab.lease") != null) app.sources(Lease.class);
    if (Boolean.getBoolean("lab.filter")) app.sources(Filter.class);
    var context = app.run(args);
    var client = context.getBean(RestClient.Builder.class).build();
    var plain = RestClient.create();
    var jdk = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    Proc.serve(
        "factory=" + context.getBean(ClientHttpRequestFactory.class).getClass().getSimpleName(),
        words ->
            switch (words[0]) {
              case "get" -> together(Integer.parseInt(words[2]), () -> get(client, words[1]));
              case "create" -> together(1, () -> get(plain, words[1]));
              // no Spring at all: what the timeout of the JDK itself covers
              case "raw" ->
                  together(
                      1,
                      () ->
                          jdk.send(
                                  HttpRequest.newBuilder(URI.create(words[1]))
                                      .timeout(Duration.ofMillis(Long.parseLong(words[2])))
                                      .build(),
                                  HttpResponse.BodyHandlers.ofString())
                              .body());
              default -> throw new IllegalArgumentException(words[0]);
            });
  }

  static String get(RestClient client, String url) {
    return client.get().uri(url).retrieve().body(String.class);
  }

  record Call(long ms, String error) {}

  /** n calls at once: how long the fastest and the slowest took, how many failed, and why. */
  static String together(int n, Callable<String> call) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var pending = new ArrayList<Future<Call>>();
      for (int i = 0; i < n; i++)
        pending.add(
            executor.submit(() -> {
              long t = System.nanoTime();
              String error = null;
              try {
                call.call();
              } catch (Exception e) {
                error = chain(e);
              }
              return new Call((System.nanoTime() - t) / 1_000_000, error);
            }));
      var calls = new ArrayList<Call>();
      for (var f : pending) calls.add(f.get());
      var bad = calls.stream().filter(c -> c.error != null).toList();
      var good = calls.stream().filter(c -> c.error == null).toList();
      return "failed=%d|failedMax=%d|okMax=%d|error=%s"
          .formatted(bad.size(), max(bad), max(good), bad.isEmpty() ? "-" : bad.getFirst().error);
    }
  }

  static long max(List<Call> calls) {
    return calls.stream().mapToLong(Call::ms).max().orElse(-1);
  }

  /** The exception and its causes, with the message of the last one. */
  static String chain(Throwable e) {
    var names = new StringBuilder(e.getClass().getSimpleName());
    while (e.getCause() != null)
      names.append(" <- ").append((e = e.getCause()).getClass().getSimpleName());
    return (names + ": " + e.getMessage()).replace('|', '/').replace('\n', ' ');
  }
}

/**
 * There is no Boot property for how long to wait for a pooled connection. Loaded only when Apache
 * is there. Not nested in Caller, or Spring would always pick it up.
 */
class Lease {
  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<HttpComponentsClientHttpRequestFactoryBuilder>
      leaseTimeout() {
    return b ->
        b.withDefaultRequestConfigCustomizer(
            c -> c.setConnectionRequestTimeout(Long.getLong("lab.lease"), TimeUnit.MILLISECONDS));
  }
}

class Filter {
  @Bean
  InetAddressFilter onlyExternal() {
    return InetAddressFilter.externalAddresses();
  }
}
