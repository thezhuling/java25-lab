package lab.restclient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 22-restclient
/// ```
///
/// The suppliers are on 127.0.0.1, ::1 plays an internal service they must not lead to. Needs the
/// MySQL of bin/up, uses its own database lesson_22 there and drops it afterwards.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int READ = 600;

  enum Beta {
    NORMAL,
    REDIRECTS,
    ANSWERS_LATE,
    DRIPS
  }

  static final AtomicInteger calls = new AtomicInteger();
  static volatile Beta beta = Beta.NORMAL;
  static volatile int internalPort;
  static int failed =
      1; // until the last check is done, so that an exception never looks like a pass
  static Path log;
  static String base;

  record Answer(int status, String body, long ms) {
    int failures() {
      return status == 200 ? body.split("FAILED", -1).length - 1 : -1;
    }
  }

  static void run(Path jar) throws Exception {
    sql("drop database if exists lesson_22", "create database lesson_22");
    var dir = Files.createTempDirectory("lab-modern");
    var suppliers = suppliers();
    try (var internal = new Peer.Internal()) {
      internalPort = internal.port;
      internal.v6.createContext(
          "/beta",
          x -> {
            internal.hits.incrementAndGet();
            Peer.answer(x, 200, "application/json", "{\"items\":[]}");
          });
      var extract =
          new ProcessBuilder(
                  Proc.java(),
                  "-Djarmode=tools",
                  "-jar",
                  jar.toAbsolutePath().toString(),
                  "extract",
                  "--force",
                  "--destination",
                  dir.toString())
              .redirectErrorStream(true)
              .start();
      var out = new String(extract.getInputStream().readAllBytes());
      if (extract.waitFor() != 0) throw new IllegalStateException(out);
      var classpath =
          dir.resolve(jar.getFileName()) + File.pathSeparator + dir.resolve("lib") + "/*";
      int port = suppliers.getAddress().getPort();
      boolean started =
          with(classpath, port, () -> allowed(internal), "--supplier.allowed-addresses=127.0.0.1")
              & with(
                  classpath,
                  port,
                  ModernCheck::notAllowed,
                  "--supplier.allowed-addresses=192.0.2.1");
      if (started) failed--;
    } finally {
      suppliers.stop(0);
      sql("drop database if exists lesson_22");
      try (var files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
      }
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
      System.exit(failed == 0 ? 0 : 1);
    }
  }

  interface Checks {
    void run() throws Exception;
  }

  static void allowed(Peer.Internal internal) throws Exception {
    System.out.println(
        "\nsupplier.allowed-addresses=127.0.0.1, supplier.read-timeout=" + READ + "ms");
    var a = search();
    verdict(a.failures() == 0, "the suppliers are allowed, a search is complete", a);
    beta = Beta.REDIRECTS;
    a = search();
    verdict(
        internal.hits.get() == 0,
        "beta answers 302 to an internal address: the internal service is not called",
        internal.hits + " calls");
    verdict(a.failures() == 1, "    and beta is FAILED, the other two are not", a);
    beta = Beta.ANSWERS_LATE;
    a = search();
    verdict(
        a.failures() == 1 && a.ms < 2 * READ,
        "beta answers after 1500 ms: FAILED after " + a.ms + " ms",
        a);
    beta = Beta.DRIPS;
    a = search();
    verdict(
        a.failures() == 1 && a.ms < 2 * READ,
        "beta sends its body in pieces for 2400 ms: FAILED after " + a.ms + " ms",
        a);
    beta = Beta.NORMAL;
    a = search();
    verdict(a.failures() == 0, "after that a search is complete again", a);
  }

  static void notAllowed() throws Exception {
    System.out.println(
        "\nsupplier.allowed-addresses=192.0.2.1, so the suppliers are not on the list");
    calls.set(0);
    var a = search();
    verdict(calls.get() == 0, "no supplier is called", calls + " calls");
    verdict(a.failures() == 3, "    and all three are FAILED, with status 200", a);
  }

  static boolean with(String classpath, int supplierPort, Checks checks, String... more)
      throws Exception {
    log = Files.createTempFile("modern", ".log");
    var command =
        new ArrayList<>(
            List.of(
                Proc.java(),
                "-Xmx512m",
                "-Duser.timezone=Asia/Shanghai",
                "-cp",
                classpath,
                "lab.modern.ModernApp",
                "--server.port=0",
                "--supplier.url=http://127.0.0.1:" + supplierPort,
                "--supplier.read-timeout=" + READ + "ms",
                "--spring.datasource.url=" + MYSQL + "lesson_22" + OPTIONS,
                "--spring.jpa.hibernate.ddl-auto=create",
                "--management.tracing.export.enabled=false"));
    command.addAll(List.of(more));
    var modern =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    Proc.all.add(modern);
    try {
      var port = port(modern);
      if (port == null) {
        var lines = Files.readAllLines(log);
        verdict(
            false,
            "modern starts",
            String.join("\n        ", lines.subList(Math.max(0, lines.size() - 15), lines.size())));
        return false;
      }
      base = "http://127.0.0.1:" + port;
      for (int i = 0; i < 20; i++) search(); // warm up
      checks.run();
      return true;
    } finally {
      modern.destroyForcibly().waitFor();
      Files.delete(log);
    }
  }

  static Answer search() throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      var request =
          HttpRequest.newBuilder(URI.create(base + "/quotes"))
              .header("Content-Type", "application/json")
              .timeout(Duration.ofSeconds(20))
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}"))
              .build();
      long t = System.nanoTime();
      var r = client.send(request, HttpResponse.BodyHandlers.ofString());
      return new Answer(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
    }
  }

  static String port(Process p) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return m.group(1);
      if (p.waitFor(200, TimeUnit.MILLISECONDS)) return null;
    }
    return null;
  }

  static HttpServer suppliers() throws IOException {
    var s = Peer.server("127.0.0.1", 0);
    s.createContext("/alpha/", x -> supplier(x, "application/json", "{\"offers\":[]}"));
    s.createContext("/beta/", ModernCheck::beta);
    s.createContext(
        "/gamma/",
        x ->
            supplier(
                x,
                "text/xml;charset=GB18030",
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>"));
    return s;
  }

  static void supplier(HttpExchange x, String type, String body) throws IOException {
    calls.incrementAndGet();
    x.getRequestBody().readAllBytes();
    Peer.answer(x, 200, type, body);
  }

  static void beta(HttpExchange x) throws IOException {
    switch (beta) {
      case NORMAL -> supplier(x, "application/json", "{\"items\":[]}");
      case ANSWERS_LATE -> {
        Peer.sleep(1500);
        supplier(x, "application/json", "{\"items\":[]}");
      }
      case REDIRECTS -> {
        x.getResponseHeaders().set("Location", "http://[::1]:" + internalPort + "/beta");
        x.sendResponseHeaders(302, -1);
        x.close();
      }
      case DRIPS -> {
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.sendResponseHeaders(200, 0);
        try (var out = x.getResponseBody()) {
          for (char c : "{\"items\":[]}".toCharArray()) {
            out.write(c);
            out.flush();
            Peer.sleep(200);
          }
        } catch (IOException e) {
          /* the caller has gone, as it should */
        }
      }
    }
  }

  static void sql(String... statements) throws Exception {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   " + seen));
  }
}
