package lab.migration;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A service in its own JVM on a random port. */
class Service implements AutoCloseable {
  final int port;
  final boolean up;
  private final Process process;
  private final Path log;

  Service(
      Path jdk,
      List<String> jvmArgs,
      Map<String, String> env,
      List<String> program,
      List<String> args,
      String healthPath)
      throws Exception {
    port = freePort();
    log = Files.createTempFile(Shell.temp, "service", ".txt");
    var command = new ArrayList<String>();
    command.add(jdk.resolve("bin/java").toString());
    command.addAll(jvmArgs);
    command.addAll(program);
    for (var a : args) command.add(a.replace("{port}", "" + port));
    process = Shell.start(Shell.temp, env, log, command.toArray(String[]::new));
    up = waitFor(healthPath);
  }

  private boolean waitFor(String path) throws InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(2))
            .build();
    try (var http = HttpClient.newHttpClient()) {
      for (int i = 0; i < 300 && process.isAlive(); i++) {
        try {
          http.send(request, BodyHandlers.discarding());
          return true;
        } catch (IOException e) {
          Thread.sleep(200);
        }
      }
    }
    return false;
  }

  String log() throws IOException {
    return Files.readString(log);
  }

  /** What a developer would read first after a failed start. */
  List<String> whyNot() throws IOException {
    var lines = log().lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
    int i = lines.indexOf("Description:");
    if (i >= 0)
      return lines.stream().skip(i + 1).takeWhile(l -> !l.equals("Action:")).limit(3).toList();
    return lines.stream()
        .filter(l -> l.startsWith("Caused by:") || l.contains("Exception:"))
        .map(l -> l.length() > 300 ? l.substring(0, 300) + "..." : l)
        .toList()
        .reversed()
        .stream()
        .limit(2)
        .toList();
  }

  static int freePort() throws IOException {
    try (var s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  @Override
  public void close() throws InterruptedException {
    process.destroy();
    if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
    Shell.CHILDREN.remove(process);
  }
}
