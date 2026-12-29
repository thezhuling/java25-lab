package lab.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.file.Files;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientSsl;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

class Tls {
  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
  @Import(Endpoints.class)
  static class App {}

  /** Both answer with the client's port: the same port means the same connection. */
  @RestController
  static class Endpoints {
    @GetMapping("/keep")
    String keep(HttpServletRequest r) {
      return "port " + r.getRemotePort();
    }

    @GetMapping("/close")
    ResponseEntity<String> close(HttpServletRequest r) {
      return ResponseEntity.ok().header("Connection", "close").body("port " + r.getRemotePort());
    }
  }

  static final List<String> problems = new CopyOnWriteArrayList<>();

  static ServletWebServerApplicationContext start(Certificates files, boolean verifyKeys)
      throws Exception {
    files.certificate("server-a", "server.crt");
    files.key("server-a", "server.key");
    files.certificate("ca-1", "trust.crt");
    var args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--server.ssl.bundle=server",
                "--server.tomcat.keep-alive-timeout=60s",
                "--spring.ssl.bundle.watch.file.quiet-period=3s", // the default is 10 s
                "--spring.ssl.bundle.pem.server.reload-on-update=true",
                "--spring.ssl.bundle.pem.server.keystore.certificate="
                    + files.location("server.crt"),
                "--spring.ssl.bundle.pem.server.keystore.private-key="
                    + files.location("server.key"),
                "--spring.ssl.bundle.pem.server.keystore.verify-keys=" + verifyKeys));
    for (var client : List.of("client", "client-watched")) {
      args.add("--spring.ssl.bundle.pem." + client + ".reload-on-update=true");
      args.add(
          "--spring.ssl.bundle.pem."
              + client
              + ".truststore.certificate="
              + files.location("trust.crt"));
    }
    var context =
        (ServletWebServerApplicationContext)
            SpringApplication.run(App.class, args.toArray(String[]::new));
    var appender =
        new AppenderBase<ILoggingEvent>() {
          @Override
          protected void append(ILoggingEvent e) {
            if (e.getLevel().isGreaterOrEqual(Level.WARN))
              problems.add(
                  e.getLevel()
                      + " "
                      + e.getFormattedMessage()
                      + (e.getThrowableProxy() == null
                          ? ""
                          : ": " + e.getThrowableProxy().getMessage()));
          }
        };
    appender.start();
    ((Logger) LoggerFactory.getLogger("ROOT")).addAppender(appender);
    return context;
  }

  // --- required 1

  static void rotate() throws Exception {
    var dir = Files.createTempDirectory("lesson14-tls");
    try {
      var files = new Certificates(dir);
      try (var context = start(files, false)) {
        int port = context.getWebServer().getPort();
        var url = "https://127.0.0.1:" + port;
        var ssl = context.getBean(RestClientSsl.class);
        var bundles = context.getBean(SslBundles.class);
        Callable<RestClient> fromBundle =
            () ->
                context
                    .getBean(RestClient.Builder.class)
                    .baseUrl(url)
                    .apply(ssl.fromBundle("client"))
                    .build();

        RestClient early = fromBundle.call(), pooled = fromBundle.call();
        var rebuilt =
            new AtomicReference<>(
                context
                    .getBean(RestClient.Builder.class)
                    .baseUrl(url)
                    .apply(ssl.fromBundle("client-watched"))
                    .build());
        var updates = new AtomicInteger();
        bundles.addBundleUpdateHandler(
            "client-watched",
            bundle -> {
              rebuilt.set(
                  context
                      .getBean(RestClient.Builder.class)
                      .baseUrl(url)
                      .apply(ssl.fromBundle(bundle))
                      .build());
              updates.incrementAndGet();
            });

        try (var old = new OpenConnection(port)) {
          say("P7", "start: a new connection gets", handshake(port));
          say(
              "P7",
              "start: the connection we keep open got",
              old.certificate() + ", request " + old.request());
          say("P8", "start: early RestClient, new connection", get(early, "/close"));
          say("P8", "start: early RestClient, pooled connection", get(pooled, "/keep"));

          System.out.println("R -- renewal: server-b from the same issuer, clients unchanged");
          files.certificate("server-b", "server.crt");
          files.key("server-b", "server.key");
          say("P7", "renewed: a new connection gets", waitFor(() -> handshake(port), "server-b"));
          say(
              "P7",
              "renewed: the open connection still has",
              old.certificate() + ", request " + old.request());
          say("P8", "renewed: early RestClient, new connection", get(early, "/close"));
          say("P8", "renewed: early RestClient, pooled connection", get(pooled, "/keep"));

          System.out.println("R -- new issuer: server-c from ca-2, trust.crt becomes ca-2");
          files.certificate("server-c", "server.crt");
          files.key("server-c", "server.key");
          files.certificate("ca-2", "trust.crt");
          say(
              "P7",
              "new issuer: a new connection gets",
              waitFor(() -> handshake(port), "server-c"));
          waitFor(() -> "" + updates.get(), "1");
          say(
              "P7",
              "new issuer: the open connection still has",
              old.certificate() + ", request " + old.request());
          say("P8", "new issuer: early RestClient, new connection", get(early, "/close"));
          say("P8", "new issuer: early RestClient, pooled connection", get(pooled, "/keep"));
          say("P8", "new issuer: the same, last use before it closes", get(pooled, "/close"));
          say("P8", "new issuer: the same, once more", get(pooled, "/keep"));
          say(
              "P8",
              "new issuer: RestClient built now, same bundle",
              get(fromBundle.call(), "/close"));
          say("P8", "new issuer: RestClient rebuilt in the handler", get(rebuilt.get(), "/close"));
          problems.stream().distinct().forEach(p -> say("P8", "logged", p));
        }
      }
    } finally {
      Child.delete(dir);
    }
  }

  // --- not predicted: a renewal that takes longer than the quiet period

  static void halfReplaced(String verify) throws Exception {
    var dir = Files.createTempDirectory("lesson14-tls");
    try {
      var files = new Certificates(dir);
      try (var context = start(files, Boolean.parseBoolean(verify))) {
        int port = context.getWebServer().getPort();
        var reloads = new AtomicInteger();
        context
            .getBean(SslBundles.class)
            .addBundleUpdateHandler("server", _ -> reloads.incrementAndGet());
        files.certificate("server-b", "server.crt");
        waitFor(() -> "" + (reloads.get() > 0 || !problems.isEmpty()), "true");
        var name = "verify-keys=" + verify + ": ";
        say("--", name + "new certificate, old key", handshake(port));
        problems.stream()
            .distinct()
            .forEach(p -> say("--", name + "logged", p.replace(dir.toString(), "")));
        files.key("server-b", "server.key");
        say("--", name + "the key has arrived too", waitFor(() -> handshake(port), "server-b"));
      }
    } finally {
      Child.delete(dir);
    }
  }

  // --- helpers

  static void say(String prediction, String what, String value) {
    System.out.printf("R %s %-52s %s%n", prediction, what, value);
  }

  static String get(RestClient client, String path) {
    try {
      return "ok, " + client.get().uri(path).retrieve().body(String.class);
    } catch (Exception e) {
      Throwable root = e;
      while (root.getCause() != null) root = root.getCause();
      return "FAILED " + root.getClass().getSimpleName() + ": " + root.getMessage();
    }
  }

  static String handshake(int port) {
    try (var c = new OpenConnection(port)) {
      return c.certificate();
    } catch (Exception e) {
      return "FAILED " + e.getClass().getSimpleName() + ": " + e.getMessage();
    }
  }

  static String waitFor(Callable<String> what, String expected) throws Exception {
    long end = System.nanoTime() + 40_000_000_000L;
    String now;
    while (!(now = what.call()).equals(expected)) {
      if (System.nanoTime() > end)
        return now + " (gave up after 40 s waiting for " + expected + ")";
      Thread.sleep(200);
    }
    return now;
  }

  /** A TLS connection that accepts any certificate, so that we can look at it. */
  static class OpenConnection implements AutoCloseable {
    private final SSLSocket socket;
    private final BufferedReader in;

    OpenConnection(int port) throws Exception {
      var context = SSLContext.getInstance("TLS");
      context.init(null, new TrustManager[] {new AcceptAll()}, null);
      socket = (SSLSocket) context.getSocketFactory().createSocket("127.0.0.1", port);
      socket.setSoTimeout(5000);
      socket.startHandshake();
      in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
    }

    String certificate() throws IOException {
      return ((X509Certificate) socket.getSession().getPeerCertificates()[0])
          .getSubjectX500Principal()
          .getName()
          .replace("CN=", "");
    }

    String request() throws IOException {
      socket.getOutputStream().write("GET /keep HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes());
      var status = in.readLine();
      if (status == null) return "connection closed";
      int length = 0;
      for (String line; !(line = in.readLine()).isEmpty(); )
        if (line.toLowerCase().startsWith("content-length:"))
          length = Integer.parseInt(line.substring(15).strip());
      var body = new char[length];
      for (int n = 0; n < length; ) n += in.read(body, n, length - n);
      return status.strip() + " " + new String(body);
    }

    @Override
    public void close() throws IOException {
      socket.close();
    }
  }

  static class AcceptAll extends X509ExtendedTrustManager {
    public void checkClientTrusted(X509Certificate[] c, String a) {}

    public void checkServerTrusted(X509Certificate[] c, String a) {}

    public void checkClientTrusted(X509Certificate[] c, String a, Socket s) {}

    public void checkServerTrusted(X509Certificate[] c, String a, Socket s) {}

    public void checkClientTrusted(X509Certificate[] c, String a, SSLEngine e) {}

    public void checkServerTrusted(X509Certificate[] c, String a, SSLEngine e) {}

    public X509Certificate[] getAcceptedIssuers() {
      return new X509Certificate[0];
    }
  }
}
