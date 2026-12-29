package lab.httpclient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 21-jdk-httpclient
/// ```
///
/// Puts httpclient5 on the classpath of modern, as if some other dependency had brought it in.
/// Needs the MySQL of bin/up, uses its own database lesson_21 there and drops it afterwards.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int SEARCHES = 40;
  static final AtomicInteger now = new AtomicInteger(),
      peak = new AtomicInteger(),
      upgrades = new AtomicInteger();
  static final ConcurrentSkipListSet<String> agents = new ConcurrentSkipListSet<>();
  static final Set<Integer> connections = ConcurrentHashMap.newKeySet();
  static volatile int latencyMs = 5, betaMs;
  static int failed =
      1; // until the last check is done, so that an exception never looks like a pass
  static Path log;
  static String base;

  record Answer(int status, String body, long ms) {
    boolean complete() {
      return status == 200 && !body.contains("FAILED") && !body.contains("RATE_LIMITED");
    }
  }

  static void run(Path jar) throws Exception {
    // the check of lesson 19: more idle connections than the default 200, and no delay for small
    // answers
    System.setProperty("sun.net.httpserver.nodelay", "true");
    System.setProperty("sun.net.httpserver.maxIdleConnections", "10000");
    sql("drop database if exists lesson_21", "create database lesson_21");
    var dir = Files.createTempDirectory("lab-modern");
    var suppliers = suppliers();
    try {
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
      // its own httpclient5 first, if the learner has added one
      var classpath =
          dir.resolve(jar.getFileName())
              + File.pathSeparator
              + dir.resolve("lib")
              + "/*"
              + File.pathSeparator
              + Proc.libs(Proc::isApache);
      int port = suppliers.getAddress().getPort();
      boolean started =
          with(classpath, port, ModernCheck::pinned, "--supplier.read-timeout=600ms")
              & with(
                  classpath,
                  port,
                  ModernCheck::chosen,
                  "--spring.http.clients.imperative.factory=http-components");
      if (started) failed--;
    } finally {
      suppliers.stop(0);
      sql("drop database if exists lesson_21");
      try (var files = Files.walk(dir)) {
        files.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
      }
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
      System.exit(failed == 0 ? 0 : 1);
    }
  }

  interface Checks {
    void run() throws Exception;
  }

  /** With the configuration of the learner: the extra dependency must not change anything. */
  static void pinned() throws Exception {
    System.out.println("\nhttpclient5 is on the classpath, your configuration");
    reset(200);
    var answers = search(SEARCHES);
    verdict(
        agents.size() == 1 && agents.first().startsWith("Java-http-client"),
        "the suppliers are still called by the JDK client",
        agents);
    verdict(
        peak.get() == 48,
        SEARCHES
            + " searches at once: the suppliers see 48 calls at a time, the limit of lesson 7 and"
            + " not the one of a pool",
        peak);
    verdict(
        answers.stream().allMatch(Answer::complete),
        "all of them complete",
        answers.stream().filter(a -> !a.complete()).limit(1).toList());
    verdict(
        upgrades.get() == 0,
        "HTTP/1.1 is still asked for, no Upgrade header",
        upgrades + " requests with one");
    int first = connections.size();
    search(SEARCHES);
    verdict(
        connections.size() - first <= 5,
        "a second wave uses the same connections (" + first + ")",
        connections.size() - first + " new ones");
    reset(5);
    betaMs = 1500;
    var slow = search(1).getFirst();
    betaMs = 0;
    verdict(
        slow.status == 200 && slow.body.contains("FAILED") && slow.ms < 1200,
        "supplier.read-timeout still works: 600 ms, a supplier needs 1500 ms, one FAILED after "
            + slow.ms
            + " ms",
        slow);
  }

  /**
   * Boot is told to use Apache: this only has an effect if the gateway lets Boot build its client.
   */
  static void chosen() throws Exception {
    System.out.println("\nstarted with spring.http.clients.imperative.factory=http-components");
    reset(200);
    var answers = search(SEARCHES);
    verdict(
        agents.size() == 1 && agents.first().startsWith("Apache-HttpClient"),
        "the gateway uses the client Boot chooses",
        agents);
    System.out.println(
        "      for comparison: now the suppliers see "
            + peak
            + " calls at a time, "
            + answers.stream().filter(Answer::complete).count()
            + " of "
            + SEARCHES
            + " searches are complete");
  }

  static void reset(int latency) {
    latencyMs = latency;
    peak.set(0);
    upgrades.set(0);
    agents.clear();
    connections.clear();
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
                "--spring.datasource.url=" + MYSQL + "lesson_21" + OPTIONS,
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
      reset(5);
      for (int i = 0; i < 20; i++) search(5); // warm up
      checks.run();
      return true;
    } finally {
      modern.destroyForcibly().waitFor();
      Files.delete(log);
    }
  }

  static List<Answer> search(int n) throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var request =
          HttpRequest.newBuilder(URI.create(base + "/quotes"))
              .header("Content-Type", "application/json")
              .timeout(Duration.ofSeconds(20))
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}"))
              .build();
      var pending = new ArrayList<Future<Answer>>();
      for (int i = 0; i < n; i++)
        pending.add(
            executor.submit(() -> {
              long t = System.nanoTime();
              var r = client.send(request, HttpResponse.BodyHandlers.ofString());
              return new Answer(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
            }));
      var answers = new ArrayList<Answer>();
      for (var f : pending) answers.add(f.get());
      return answers;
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
    var s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4096);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    s.createContext("/alpha/", x -> answer(x, 0, "{\"offers\":[]}", "application/json"));
    s.createContext("/beta/", x -> answer(x, betaMs, "{\"items\":[]}", "application/json"));
    s.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                0,
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    s.start();
    return s;
  }

  static void answer(HttpExchange x, int extraMs, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    peak.accumulateAndGet(now.incrementAndGet(), Math::max);
    agents.add(String.valueOf(x.getRequestHeaders().getFirst("User-Agent")));
    connections.add(x.getRemoteAddress().getPort());
    if (x.getRequestHeaders().containsKey("Upgrade")) upgrades.incrementAndGet();
    try {
      Thread.sleep(latencyMs + extraMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    now.decrementAndGet(); // before the answer goes out, or the next call could be counted
    // together with this one
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(200, body.length());
    x.getResponseBody().write(body.getBytes());
    x.close();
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
