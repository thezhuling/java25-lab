package lab.db.check;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** modern in a JVM of its own, on a random port, with the endpoints of Extra. */
class Modern implements AutoCloseable {
  final Path log = Files.createTempFile("modern", ".log");
  private final Path classes = Files.createTempDirectory("extra");
  private final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private final Process process;
  private int port, management;

  /** Code 0 means that there was no answer in time. */
  record Answer(int code, String body, long ms) {}

  Modern(Path jar, int mysql) throws Exception {
    var target = classes.resolve(Extra.class.getName().replace('.', '/') + ".class");
    Files.createDirectories(target.getParent());
    try (var in = Extra.class.getResourceAsStream("Extra.class")) {
      Files.copy(in, target);
    }
    log.toFile().deleteOnExit();
    for (var p :
        List.of(
            classes, classes.resolve("lab"), classes.resolve("lab/db"), target.getParent(), target))
      p.toFile().deleteOnExit(); // in reverse order
    process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-Dloader.path=" + classes,
                "-Dloader.main=lab.modern.ModernApp",
                "-cp",
                jar.toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
                "--spring.main.sources=" + Extra.class.getName(),
                "--server.port=0",
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:"
                    + mysql
                    + "/quotes_modern?useSSL=false&allowPublicKeyRetrieval=true",
                // of its own, so that it still answers when all threads of the service wait
                "--management.server.port=0",
                "--management.endpoints.web.exposure.include=metrics")
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    Runtime.getRuntime().addShutdownHook(new Thread(process::destroyForcibly));
    for (int i = 0; management == 0; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(log());
      if (m.find()) port = Integer.parseInt(m.group(1));
      if (port > 0 && m.find()) management = Integer.parseInt(m.group(1));
      if (management > 0) break;
      if (i > 300 || !process.isAlive())
        throw new IllegalStateException("modern did not start\n" + log());
      Thread.sleep(200);
    }
  }

  String log() throws Exception {
    return Files.readString(log);
  }

  Answer get(String path, int seconds) {
    return get(port, path, seconds);
  }

  private Answer get(int port, String path, int seconds) {
    long t = System.nanoTime();
    int code = 0;
    String body = "";
    try {
      var r =
          http.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                  .timeout(Duration.ofSeconds(seconds))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      code = r.statusCode();
      body = r.body();
    } catch (Exception e) {
      body = e.toString();
    }
    return new Answer(code, body, (System.nanoTime() - t) / 1_000_000);
  }

  double metric(String name, String statistic) {
    var answer = get(management, "/actuator/metrics/hikaricp.connections" + name, 5).body;
    var m =
        Pattern.compile("\"statistic\":\"" + statistic + "\",\"value\":([-0-9.E]+)")
            .matcher(answer);
    if (!m.find()) throw new IllegalStateException("no metric " + name + ": " + answer);
    return Double.parseDouble(m.group(1));
  }

  /** Threads that have a class of modern or Extra in their stack, by what they are doing. */
  List<String> threads() throws Exception {
    var dir = Files.createTempDirectory("lab-dump");
    var file = dir.resolve("threads.txt");
    new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin/jcmd").toString(),
            "" + process.pid(),
            "Thread.dump_to_file",
            file.toString())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start()
        .waitFor();
    var found = new java.util.TreeMap<String, Integer>();
    for (var t : Files.readString(file).split("\n(?=#\\d+ )"))
      if (t.contains("lab.modern.") || t.contains("lab.db.check."))
        found.merge(
            t.contains("ConcurrentBag.borrow")
                ? "in HikariPool.getConnection"
                : t.contains("com.mysql.cj")
                    ? "in the MySQL driver, waiting for an answer"
                    : t.contains("Extra.sleep")
                        ? "in Extra.sleep, called by Extra.confirm"
                        : "elsewhere",
            1,
            Integer::sum);
    Files.delete(file);
    Files.delete(dir);
    var all = new ArrayList<String>();
    found.forEach((where, n) -> all.add(n + " " + where));
    return all;
  }

  @Override
  public void close() throws Exception {
    process.destroyForcibly().waitFor();
    http.shutdownNow();
    Files.delete(log);
    try (var files = Files.walk(classes)) {
      for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
  }
}
