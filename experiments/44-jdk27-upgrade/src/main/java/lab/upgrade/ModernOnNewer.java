package lab.upgrade;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// Not part of the lesson run: one jar built with 25 is started on the newer JDK, once with a
/// recording, once with final fields denied, once with the memory methods of `Unsafe` denied.
///
/// ```bash
/// LAB_MODERN=modern/target/modern.jar bin/lesson 44-jdk27-upgrade
/// ```
///
/// One search and one read are sent. This is a first look, the 14 samples are the real check.
class ModernOnNewer {
  static void run(Path jar) throws Exception {
    Db.create();
    var directory = Files.createTempDirectory("lab-44");
    var suppliers = suppliers();
    try {
      var recording = directory.resolve("modern.jfr");
      start(jar, suppliers, directory, "-XX:StartFlightRecording:filename=" + recording);
      FinalFields.print("    ", recording);
      start(jar, suppliers, directory, FinalFields.OPTION + "deny");
      start(jar, suppliers, directory, "--sun-misc-unsafe-memory-access=deny");
    } finally {
      suppliers.stop(0);
      Child.delete(directory);
      Db.drop();
    }
  }

  private static void start(Path jar, HttpServer suppliers, Path directory, String option)
      throws Exception {
    Main.title("modern on 27, " + option.replaceAll("=/.*", "=..."));
    var log = directory.resolve("modern.log");
    var command =
        new ArrayList<>(List.of(Child.NEW.resolve("bin/java").toString(), option, "-Xmx512m"));
    command.addAll(
        List.of(
            "-Duser.timezone=Asia/Shanghai",
            "-jar",
            jar.toAbsolutePath().toString(),
            "--server.port=0",
            "--supplier.url=http://127.0.0.1:" + suppliers.getAddress().getPort(),
            "--spring.datasource.url=" + Db.URL,
            "--spring.jpa.hibernate.ddl-auto=update"));
    var app =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      var port = port(app, log);
      System.out.println("starts: " + (port != null));
      if (port != null) {
        var body = "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}";
        var url = "http://127.0.0.1:" + port + "/quotes";
        var search =
            HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        System.out.println("POST /quotes   " + send(search));
        System.out.println(
            "GET  /quotes/1 " + send(HttpRequest.newBuilder(URI.create(url + "/1"))));
      }
    } finally {
      app.destroy(); // SIGTERM as in bin/down, the recording is written on the way out
      if (!app.waitFor(30, TimeUnit.SECONDS)) app.destroyForcibly().waitFor();
    }
    var lines = Files.readAllLines(log);
    var warnings = lines.stream().filter(l -> l.startsWith("WARNING")).toList();
    System.out.println("lines that start with WARNING: " + warnings.size());
    warnings.forEach(l -> System.out.println("  " + FinalFields.withoutPath(l)));
    lines.stream()
        .filter(l -> l.startsWith("Caused by") || l.contains("Application run failed"))
        .limit(8)
        .forEach(System.out::println);
  }

  private static String send(HttpRequest.Builder request) throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      var response = client.send(request.build(), BodyHandlers.ofString());
      return response.statusCode() + " " + response.body();
    }
  }

  private static String port(Process app, Path log) throws Exception {
    for (int i = 0; i < 200; i++) {
      var started = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (started.find()) return started.group(1);
      if (app.waitFor(200, TimeUnit.MILLISECONDS)) return null;
    }
    return null;
  }

  private static HttpServer suppliers() throws IOException {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/alpha/",
        x ->
            answer(
                x,
                "application/json",
                "{\"offers\":[{\"flightNo\":\"LB100\",\"price\":99.5,\"currency\":\"USD\"}]}"));
    server.createContext("/beta/", x -> answer(x, "application/json", "{\"items\":[]}"));
    server.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "text/xml;charset=GB18030",
                "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body>"
                    + "<searchResponse xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>"));
    server.start();
    return server;
  }

  private static void answer(HttpExchange exchange, String type, String body) throws IOException {
    exchange.getRequestBody().readAllBytes();
    var bytes = body.getBytes(Charset.forName("GB18030"));
    exchange.getResponseHeaders().set("Content-Type", type);
    exchange.sendResponseHeaders(200, bytes.length);
    try (var out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
