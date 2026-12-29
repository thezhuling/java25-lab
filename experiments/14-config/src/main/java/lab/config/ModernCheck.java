package lab.config;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 14-config
/// ```
///
/// Starts modern on a random port with good and bad settings, against suppliers that need 700 ms.
/// Needs the MySQL of bin/up. LAB_CHECK_ARGS go to modern.
class ModernCheck {
  static final int LATENCY_MS = 700;
  static int failed;

  static void run(Path jar) throws Exception {
    var suppliers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    suppliers.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    suppliers.createContext("/alpha/", x -> answer(x, "{\"offers\":[]}", "application/json"));
    suppliers.createContext("/beta/", x -> answer(x, "{\"items\":[]}", "application/json"));
    suppliers.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    suppliers.start();
    var url = "--supplier.url=http://127.0.0.1:" + suppliers.getAddress().getPort();
    try {
      works(jar, "the defaults allow a supplier 700 ms", 0, url);
      works(jar, "supplier.read-timeout=200ms is used", 3, url, "--supplier.read-timeout=200ms");
      works(jar, "supplier.group-timeout=200ms is used", 3, url, "--supplier.group-timeout=200ms");
      works(
          jar,
          "supplier.connect-timeout=300ms is accepted",
          0,
          url,
          "--supplier.connect-timeout=300ms");
      refuses(jar, "supplier.url", "--supplier.url=");
      refuses(jar, "supplier.connect-timeout", url, "--supplier.connect-timeout=0s");
      refuses(jar, "supplier.read-timeout", url, "--supplier.read-timeout=0s");
      refuses(jar, "supplier.read-timeout", url, "--supplier.read-timeout=soon");
      refuses(jar, "supplier.group-timeout", url, "--supplier.group-timeout=-1s");
      refuses(jar, "supplier.max-concurrency", url, "--supplier.max-concurrency=0");
      refuses(jar, "supplier.read-timout", url, "--supplier.read-timout=5s");
    } finally {
      suppliers.stop(0);
    }
    System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED, " + failed + " of 11");
    if (failed > 0) System.exit(1);
  }

  static void verdict(boolean ok, String what, String seen) {
    if (!ok) failed++;
    System.out.println((ok ? "ok      " : "FAILED  ") + what + (ok ? "" : "\n        " + seen));
  }

  static void works(Path jar, String what, int unavailable, String... args) throws Exception {
    try (var modern = new Modern(jar, args);
        var client = HttpClient.newHttpClient()) {
      var port = modern.port();
      if (port == null) {
        verdict(false, what, "did not start, is MySQL up? " + modern.reason());
        return;
      }
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes"))
              .header("Content-Type", "application/json")
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}"))
              .build();
      var response = client.send(request, HttpResponse.BodyHandlers.ofString());
      long seen = Pattern.compile("FAILED").matcher(response.body()).results().count();
      verdict(
          response.statusCode() == 200 && seen == unavailable,
          what,
          "HTTP "
              + response.statusCode()
              + ", FAILED suppliers "
              + seen
              + " instead of "
              + unavailable);
    }
  }

  static void refuses(Path jar, String key, String... args) throws Exception {
    var what = "refuses to start with " + args[args.length - 1] + " and names " + key;
    try (var modern = new Modern(jar, args)) {
      boolean started = modern.port() != null;
      // the failure analysis, not the stack trace: that is what somebody on duty reads
      verdict(
          !started && modern.reason().contains(key),
          what,
          started ? "it started" : modern.reason());
    }
  }

  static class Modern implements AutoCloseable {
    final Path log = Files.createTempFile("modern", ".log");
    final Process process;

    Modern(Path jar, String... args) throws IOException {
      var command =
          new ArrayList<>(
              List.of(
                  Path.of(System.getProperty("java.home"), "bin/java").toString(),
                  "-Duser.timezone=Asia/Shanghai",
                  "-jar",
                  jar.toString(),
                  "--server.port=0"));
      command.addAll(List.of(args));
      var extra = System.getenv("LAB_CHECK_ARGS");
      if (extra != null) command.addAll(List.of(extra.strip().split("\\s+")));
      process =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
    }

    /** Null if it did not start. */
    String port() throws Exception {
      for (int i = 0; i < 300; i++) {
        var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
        if (m.find()) return m.group(1);
        if (process.waitFor(200, TimeUnit.MILLISECONDS)) return null;
      }
      return null;
    }

    String reason() throws IOException {
      var text = Files.readString(log);
      int at = text.indexOf("Description:");
      return at < 0
          ? "no failure analysis, last lines:\n" + text.substring(Math.max(0, text.length() - 1000))
          : text.substring(at + 12).strip().replace("\n", "\n        ");
    }

    @Override
    public void close() throws Exception {
      process.destroy();
      process.waitFor();
      Files.delete(log);
    }
  }

  static void answer(HttpExchange x, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    try {
      Thread.sleep(LATENCY_MS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(200, body.length());
    x.getResponseBody().write(body.getBytes());
    x.close();
  }
}
