package lab.restclient;

import java.time.Duration;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.web.client.RestClient;

/**
 * Child JVM without auto-configuration, so that an older spring-boot-http-client can be put on its
 * classpath.
 */
class FilterCaller {
  public static void main(String[] args) throws Exception {
    var settings =
        HttpClientSettings.defaults().withTimeouts(Duration.ofSeconds(1), Duration.ofSeconds(2));
    // a match means: allowed
    settings =
        switch (args[1]) {
          case "none" -> settings;
          case "external" -> settings.withInetAddressFilter(InetAddressFilter.externalAddresses());
          case "external-and-partner" ->
              settings.withInetAddressFilter(InetAddressFilter.externalAddresses().or("127.0.0.1"));
          default -> throw new IllegalArgumentException(args[1]);
        };
    if (args.length > 2) settings = settings.withRedirects(HttpRedirects.DONT_FOLLOW);
    ClientHttpRequestFactoryBuilder<?> builder =
        args[0].equals("jdk")
            ? ClientHttpRequestFactoryBuilder.jdk()
            : ClientHttpRequestFactoryBuilder.httpComponents();
    var client = RestClient.builder().requestFactory(builder.build(settings)).build();
    var version =
        java.nio.file.Path.of(
                HttpClientSettings.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .getFileName();
    Proc.serve(
        "module=" + version,
        words -> {
          try {
            var r = client.get().uri(words[0]).retrieve().toEntity(String.class);
            return "result=" + r.getStatusCode().value() + " " + r.getBody();
          } catch (RuntimeException e) {
            return "result=" + Caller.chain(e);
          }
        });
  }
}
