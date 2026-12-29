package lab.server;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** One client asks for HTTP/2 and sends 100 requests at once, each takes 200 ms. */
class Http2 {
  static final int REQUESTS = 100;
  static final String ON = "--server.http2.enabled=true", OFF = "--server.http2.enabled=false";

  static void run() throws Exception {
    ServerLab.section(
        "4 optional, HTTP/2: "
            + REQUESTS
            + " requests at once from one client that asks for HTTP/2, each takes "
            + ServerLab.WAIT_MS
            + " ms");
    System.out.println(
        "in theory: 200 ms when all run at once; 20 at a time per connection: 100 / 20 x 200 = 1000"
            + " ms");
    shoot(
        "server.http2.enabled=false, plain text, virtual ",
        null,
        List.of(),
        OFF,
        ServerLab.VIRTUAL);
    shoot(
        "server.http2.enabled=true,  plain text, platform",
        null,
        List.of(),
        ON,
        ServerLab.PLATFORM);
    shoot(
        "server.http2.enabled=true,  plain text, virtual ", null, List.of(), ON, ServerLab.VIRTUAL);
    shoot(
        "  and maxConcurrentStreamExecution=100          ",
        null,
        List.of("-Dlab.streams=100"),
        ON,
        ServerLab.VIRTUAL);
    var dir = Files.createTempDirectory("lab-tls");
    var store = dir.resolve("server.p12");
    try {
      var keytool =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin/keytool").toString(),
                  "-genkeypair",
                  "-alias",
                  "lab",
                  "-keyalg",
                  "EC",
                  "-dname",
                  "CN=localhost",
                  "-ext",
                  "san=ip:127.0.0.1",
                  "-validity",
                  "2",
                  "-storetype",
                  "PKCS12",
                  "-storepass",
                  "changeit",
                  "-keystore",
                  store.toString())
              .redirectErrorStream(true)
              .start();
      var out = new String(keytool.getInputStream().readAllBytes());
      if (keytool.waitFor() != 0) throw new IllegalStateException(out);
      var ssl =
          new String[] {
            "--server.ssl.key-store=" + store,
            "--server.ssl.key-store-password=changeit",
            ServerLab.VIRTUAL
          };
      shoot(
          "server.http2.enabled=false, TLS,        virtual ",
          store,
          List.of(),
          ssl[0],
          ssl[1],
          ssl[2],
          OFF);
      shoot(
          "server.http2.enabled=true,  TLS,        virtual ",
          store,
          List.of(),
          ssl[0],
          ssl[1],
          ssl[2],
          ON);
    } finally {
      Files.deleteIfExists(store);
      Files.delete(dir);
    }
  }

  static void shoot(String name, Path store, List<String> jvm, String... properties)
      throws Exception {
    var args = new ArrayList<>(List.of("app"));
    args.addAll(List.of(properties));
    var options = new ArrayList<>(jvm);
    options.add("-Xmx256m");
    var builder = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2);
    if (store != null) builder.sslContext(trusting(store));
    try (var server = new Proc(options, args.toArray(String[]::new));
        var client = builder.build()) {
      var request =
          HttpRequest.newBuilder(
                  URI.create(
                      (store == null ? "http" : "https")
                          + "://127.0.0.1:"
                          + server.hello.get("port")
                          + "/work?kb=0&ms="
                          + ServerLab.WAIT_MS))
              .build();
      // the first request alone: over plain text it is also the one that upgrades the connection
      var first = client.send(request, HttpResponse.BodyHandlers.ofString());
      batch(client, request);
      batch(client, request);
      var protocols = new TreeSet<String>();
      var ms = new ArrayList<Long>();
      server.ask("ports");
      for (int i = 0; i < 3; i++) ms.add(batch(client, request, protocols));
      System.out.printf(
          "P9 %s: first answer %s, then %s, %s connection(s), all 100 done after %s ms%n",
          name, first.version(), protocols, server.ask("ports").get("ports"), ms);
    }
  }

  @SafeVarargs
  static long batch(HttpClient client, HttpRequest request, TreeSet<String>... seen) {
    long t = System.nanoTime();
    var calls = new ArrayList<CompletableFuture<HttpResponse<String>>>();
    for (int i = 0; i < REQUESTS; i++)
      calls.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
    for (var c : calls) {
      var r = c.join();
      if (r.statusCode() != 200) throw new IllegalStateException("status " + r.statusCode());
      for (var s : seen) s.add(r.body().strip().split(" ")[1]); // what the server says it speaks
    }
    return (System.nanoTime() - t) / 1_000_000;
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
