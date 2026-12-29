package lab.httpclient;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * The JDK client without Spring, one JVM per variant: its system properties are read once.
 * Arguments: base address, key store, version.
 */
class Raw {
  static HttpClient.Builder builder;
  static HttpClient client;
  static String base;

  public static void main(String[] args) throws Exception {
    base = args[0];
    builder =
        HttpClient.newBuilder()
            .version(HttpClient.Version.valueOf(args[2]))
            .sslContext(trusting(Path.of(args[1])));
    client = builder.build();
    Proc.serve(
        "ready=1",
        words ->
            switch (words[0]) {
              case "shared" -> sequence(number(words[1]), false);
              case "new" -> sequence(number(words[1]), true);
              case "burst" -> load(number(words[1]), 1, number(words[2]));
              case "load" -> load(number(words[1]), number(words[2]), number(words[3]));
              case "leak" -> leak();
              case "close" -> close();
              case "unread" -> unread(words[1]);
              case "limit" -> limit();
              default -> throw new IllegalArgumentException(words[0]);
            });
  }

  static int number(String s) {
    return Integer.parseInt(s);
  }

  static HttpRequest get(String path) {
    return HttpRequest.newBuilder(URI.create(base + path)).build();
  }

  /** One request after the other, with one client for all or with a new client for each. */
  static String sequence(int n, boolean fresh) throws Exception {
    var request = get("/wait?ms=0");
    long t = System.nanoTime();
    for (int i = 0; i < n; i++) {
      if (fresh)
        try (var c = builder.build()) {
          c.send(request, BodyHandlers.ofString());
        }
      else client.send(request, BodyHandlers.ofString());
    }
    return "us=" + (System.nanoTime() - t) / 1000;
  }

  /** Threads that all start together, each sends its requests one after the other. */
  static String load(int threads, int calls, int ms) throws Exception {
    var request = get("/wait?ms=" + ms);
    var ok = new AtomicInteger();
    var failed = new AtomicInteger();
    var first = new AtomicReference<>("none");
    long us =
        together(
            threads,
            calls,
            () -> {
              try {
                if (client.send(request, BodyHandlers.ofString()).statusCode() == 200)
                  ok.incrementAndGet();
              } catch (IOException e) {
                failed.incrementAndGet();
                first.compareAndSet("none", e.toString());
              }
              return null;
            });
    return "us=%d|ok=%d|failed=%d|error=%s".formatted(us, ok.get(), failed.get(), first.get());
  }

  static long together(int threads, int calls, Callable<?> call) throws InterruptedException {
    var start = new CountDownLatch(1);
    var all = new ArrayList<Thread>();
    for (int i = 0; i < threads; i++)
      all.add(
          Thread.startVirtualThread(() -> {
            try {
              start.await();
              for (int k = 0; k < calls; k++) call.call();
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          }));
    long t = System.nanoTime();
    start.countDown();
    for (var thread : all) thread.join();
    return (System.nanoTime() - t) / 1000;
  }

  // --- optional part

  static long selectors() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(t -> t.getName().endsWith("SelectorManager"))
        .count();
  }

  static String leak() throws Exception {
    long before = selectors();
    var clients = new ArrayList<HttpClient>();
    for (int i = 0; i < 50; i++) {
      clients.add(builder.build());
      clients.getLast().send(get("/wait?ms=0"), BodyHandlers.ofString());
    }
    long open = selectors() - before;
    clients.forEach(HttpClient::close);
    return "open=%d|closed=%d".formatted(open, selectors() - before);
  }

  static String close() throws Exception {
    var c = builder.build();
    c.send(get("/wait?ms=0"), BodyHandlers.ofString()); // no handshake inside the 500 ms
    var pending = c.sendAsync(get("/wait?ms=500"), BodyHandlers.ofString());
    Thread.sleep(100);
    long t = System.nanoTime();
    c.close();
    long ms = (System.nanoTime() - t) / 1_000_000;
    String after;
    try {
      after = "status " + c.send(get("/wait?ms=0"), BodyHandlers.ofString()).statusCode();
    } catch (IOException e) {
      after = e.toString();
    }
    return "ms=%d|pending=%s|after=%s"
        .formatted(ms, pending.isDone() ? pending.get().body() : "not done", after);
  }

  /** A bare close() could wait for ever here, so shutdown() and a bounded wait. */
  static String unread(String path) throws Exception {
    var forgotten = builder.build();
    var body = forgotten.send(get(path), BodyHandlers.ofInputStream()).body();
    forgotten.shutdown();
    boolean unread = forgotten.awaitTermination(Duration.ofSeconds(1));
    body.close();
    return "unread=%s|closed=%s"
        .formatted(unread, forgotten.awaitTermination(Duration.ofSeconds(1)));
  }

  static String limit() throws Exception {
    String whole, stream;
    try {
      whole =
          client
                  .send(
                      get("/big?mb=64"), BodyHandlers.limiting(BodyHandlers.ofByteArray(), 1 << 20))
                  .body()
                  .length
              + " bytes";
    } catch (IOException e) {
      whole = e.toString();
    }
    // the same as a stream: the status is there before the limit is reached
    var response =
        client.send(
            get("/big?mb=64"), BodyHandlers.limiting(BodyHandlers.ofInputStream(), 1 << 20));
    long read = 0;
    try (var in = response.body()) {
      var buffer = new byte[8192];
      for (int n; (n = in.read(buffer)) > 0; ) read += n;
      stream = "no error";
    } catch (IOException e) {
      stream = e + ", cause " + e.getCause();
    }
    return "whole=%s|status=%d|read=%d|stream=%s"
        .formatted(whole, response.statusCode(), read, stream);
  }

  static SSLContext trusting(Path store) throws Exception {
    var keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keys.load(in, "changeit".toCharArray());
    }
    // a key entry is not a trust anchor, so put the certificate in on its own
    var trusted = KeyStore.getInstance("PKCS12");
    trusted.load(null, null);
    trusted.setCertificateEntry("lab", keys.getCertificate("lab"));
    var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init(trusted);
    var context = SSLContext.getInstance("TLS");
    context.init(null, factory.getTrustManagers(), null);
    return context;
  }
}
