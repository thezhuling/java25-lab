package lab.http3;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Version;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpOption;
import java.net.http.HttpOption.Http3DiscoveryMode;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import lab.http3.exercise.Http3Caller.Strategy;

/// One client and its requests, in one of the four ways to ask for HTTP/3.
class Calls implements AutoCloseable {
  private final HttpClient client;
  private final Strategy strategy;
  private final int port;
  private final Duration timeout;
  private final boolean resend;

  /// `connectTimeout` may be null. With `resend`, a request that got no connection is sent again
  /// over TCP.
  Calls(Strategy strategy, int port, Duration timeout, Duration connectTimeout, boolean resend) {
    this.strategy = strategy;
    this.port = port;
    this.timeout = timeout;
    this.resend = resend;
    var builder = HttpClient.newBuilder().sslContext(tls());
    if (connectTimeout != null) builder.connectTimeout(connectTimeout);
    if (strategy == Strategy.CLIENT) builder.version(Version.HTTP_3);
    this.client = builder.build();
  }

  record Result(long millis, Version version, String text) {}

  Result get() throws InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/")).timeout(timeout);
    if (strategy != Strategy.CLIENT) request.version(Version.HTTP_3);
    switch (strategy) {
      case ALT_SVC -> request.setOption(HttpOption.H3_DISCOVERY, Http3DiscoveryMode.ALT_SVC);
      case H3_ONLY ->
          request.setOption(HttpOption.H3_DISCOVERY, Http3DiscoveryMode.HTTP_3_URI_ONLY);
      case REQUEST, CLIENT -> {}
    }
    long start = System.nanoTime();
    try {
      return answer(start, request, "");
    } catch (HttpConnectTimeoutException | ConnectException e) {
      if (!resend) return failed(start, e);
      try {
        return answer(start, request.version(Version.HTTP_2), " sent again");
      } catch (IOException again) {
        return failed(start, again);
      }
    } catch (IOException e) {
      return failed(start, e);
    }
  }

  private Result answer(long start, HttpRequest.Builder request, String note)
      throws IOException, InterruptedException {
    var response = client.send(request.build(), BodyHandlers.ofString());
    var server = response.headers().firstValue("X-Served-Over").orElse("nothing");
    var same = server.startsWith(response.version() == Version.HTTP_3 ? "HTTP/3" : "HTTP/2");
    return new Result(
        millis(start),
        response.version(),
        response.version() + note + (same ? "" : " BUT THE SERVER SAYS " + server));
  }

  private static Result failed(long start, IOException e) {
    return new Result(millis(start), null, e.getClass().getSimpleName() + ": " + e.getMessage());
  }

  static long millis(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }

  static SSLContext tls() {
    try (var in = Files.newInputStream(Path.of("/net/cert.pem"))) {
      var trusted = KeyStore.getInstance(KeyStore.getDefaultType());
      trusted.load(null);
      trusted.setCertificateEntry(
          "lab", CertificateFactory.getInstance("X.509").generateCertificate(in));
      var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      trust.init(trusted);
      var tls = SSLContext.getInstance("TLS");
      tls.init(null, trust.getTrustManagers(), null);
      return tls;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    client.shutdownNow();
  }
}
