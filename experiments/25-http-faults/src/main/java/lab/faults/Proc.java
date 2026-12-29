package lab.faults;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** A service in a JVM of its own, on a random port. */
class Proc implements AutoCloseable {
  static final Set<Process> all = ConcurrentHashMap.newKeySet();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly)));
  }

  final Process process;
  final Path log;
  final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private String base;

  Proc(List<String> command) throws Exception {
    log = Files.createTempFile("lab-service", ".log");
    process =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    all.add(process);
  }

  /** The service of this lesson. */
  static Proc service(
      List<String> jvm, String alpha, String beta, String gamma, String client, String... args)
      throws Exception {
    var jar =
        Path.of(System.getProperty("java.class.path").split(File.pathSeparator)[0])
            .toAbsolutePath();
    var command = new ArrayList<>(List.of(java(), "-Xmx256m"));
    command.addAll(jvm);
    command.addAll(
        List.of(
            "-cp",
            jar.toString(),
            Service.class.getName(),
            "--server.port=0",
            "--server.address=127.0.0.1",
            "--logging.level.root=WARN",
            "--logging.level.org.springframework.boot.tomcat=INFO",
            "--spring.main.banner-mode=off",
            "--spring.threads.virtual.enabled=true",
            "--spring.http.clients.imperative.factory=" + client,
            "--spring.http.clients.connect-timeout=1s",
            "--spring.http.clients.read-timeout=2s",
            "--spring.http.serviceclient.alpha.base-url=" + alpha,
            "--spring.http.serviceclient.beta.base-url=" + beta,
            "--spring.http.serviceclient.gamma.base-url=" + gamma));
    command.addAll(List.of(args));
    return new Proc(command);
  }

  static String java() {
    return Path.of(System.getProperty("java.home"), "bin/java").toString();
  }

  Proc ready() throws Exception {
    for (int i = 0; i < 600 && base == null; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) base = "http://127.0.0.1:" + m.group(1);
      else if (process.waitFor(100, TimeUnit.MILLISECONDS)) break;
    }
    if (base == null)
      throw new IllegalStateException("the service did not start\n" + Files.readString(log));
    return this;
  }

  HttpResponse<String> get(String path) throws Exception {
    return send(HttpRequest.newBuilder(URI.create(base + path)));
  }

  HttpResponse<String> post(String path, String json) throws Exception {
    return send(
        HttpRequest.newBuilder(URI.create(base + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json)));
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return client.send(
        request.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
  }

  /**
   * Where the threads that call suppliers are, from outside with jcmd. Thread.print would not show
   * virtual threads.
   */
  Map<String, Integer> threads() throws Exception {
    var file = Files.createTempDirectory("lab-dump").resolve("threads.txt");
    new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin/jcmd").toString(),
            "" + process.pid(),
            "Thread.dump_to_file",
            file.toString())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start()
        .waitFor();
    var found = new TreeMap<String, Integer>();
    for (var t : Files.readString(file).split("\n(?=#\\d+ )")) {
      var where =
          t.contains("ConcurrencyThrottleSupport") || t.contains("Semaphore.acquire")
              ? "waits for a slot"
              : t.contains("HttpResponseInputStream.read")
                  ? "reads a response body"
                  : t.contains("JdkClientHttpRequest.executeInternal")
                      ? "waits for response headers"
                      : t.contains("PoolingHttpClientConnectionManager")
                          ? "waits for a pooled connection"
                          : t.contains("SocketInputStream")
                                  || t.contains("NioSocketImpl.read") && t.contains("hc.client5")
                              ? "reads from a socket"
                              : t.contains("RetryTemplate") && t.contains("Thread.sleep")
                                  ? "sleeps before a retry"
                                  : null;
      if (where != null) found.merge(where, 1, Integer::sum);
    }
    Files.delete(file);
    Files.delete(file.getParent());
    return found;
  }

  @Override
  public void close() throws Exception {
    process.destroyForcibly().waitFor();
    all.remove(process);
    Files.delete(log);
    client.shutdownNow();
  }
}
