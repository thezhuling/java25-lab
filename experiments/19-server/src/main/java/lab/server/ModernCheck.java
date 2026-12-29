package lab.server;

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
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_HEAP=256m LAB_CHECK=modern/target/modern.jar bin/lesson 19-server
/// ```
///
/// Starts modern on a random port with -Xmx$LAB_HEAP and its own database lesson_19 in the MySQL of
/// bin/up, dropped afterwards.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final String LIMIT = "quotes.max-concurrent",
      CONNECTIONS = "server.tomcat.max-connections";
  static final String GOOD =
      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}";
  static volatile int latencyMs;
  static int failed;
  static HttpClient client;
  static String base;
  static Path log;

  record Answer(int status, String body, long ms) {
    boolean complete() {
      return status == 200 && !body.contains("FAILED") && !body.contains("RATE_LIMITED");
    }
  }

  static void run(Path jar) throws Exception {
    sql("drop database if exists lesson_19", "create database lesson_19");
    var suppliers = suppliers();
    var heap = System.getenv().getOrDefault("LAB_HEAP", "256m");
    failed = 1; // until the last check is done, so that an exception never looks like a pass
    try {
      client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
      int port = suppliers.getAddress().getPort();
      if (with(jar, heap, port, _ -> refusing(), "--" + LIMIT + "=20")
          && with(jar, heap, port, p -> own(p, heap))) failed--;
    } finally {
      sql("drop database if exists lesson_19");
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
      System.exit(failed == 0 ? 0 : 1); // the threads of the suppliers would keep the JVM alive
    }
  }

  interface Checks {
    void run(Process modern) throws Exception;
  }

  static boolean with(Path jar, String heap, int supplierPort, Checks checks, String... more)
      throws Exception {
    log = Files.createTempFile("modern", ".log");
    var command =
        new ArrayList<>(
            List.of(
                Proc.java(),
                "-Xmx" + heap,
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--supplier.url=http://127.0.0.1:" + supplierPort,
                "--spring.datasource.url=" + MYSQL + "lesson_19" + OPTIONS,
                "--spring.jpa.hibernate.ddl-auto=create",
                "--management.endpoints.web.exposure.include=health,env",
                "--management.endpoint.env.show-values=always",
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
      latencyMs = 5;
      for (int i = 0; i < 100; i++) quote(GOOD); // warm up
      checks.run(modern);
      return true;
    } finally {
      modern.destroyForcibly().waitFor();
      Files.delete(log);
    }
  }

  /** Started with a limit of 20. */
  static void refusing() throws Exception {
    latencyMs = 800;
    var pending = send(60);
    Thread.sleep(400);
    var health = get("/actuator/health");
    verdict(
        health.status == 200 && health.ms < 300,
        "with " + LIMIT + "=20 and 60 searches running or refused, /actuator/health still answers",
        health);
    var answers = await(pending);
    long ok = answers.stream().filter(Answer::complete).count(),
        refused = answers.stream().filter(a -> a.status == 503).count();
    long slowest =
        answers.stream().filter(a -> a.status == 503).mapToLong(Answer::ms).max().orElse(-1);
    verdict(
        ok == 20 && refused == 40,
        "   20 are answered completely, 40 get a 503",
        "complete "
            + ok
            + ", 503 "
            + refused
            + ", statuses "
            + answers.stream().map(Answer::status).distinct().toList());
    verdict(
        refused > 0 && slowest < 500,
        "   the 503 comes at once, not after waiting",
        slowest + " ms");
    latencyMs = 50;
    int bad = 0;
    for (int i = 0; i < 30; i++) if (quote("{\"departDate\":\"nonsense\"}").status == 400) bad++;
    verdict(bad == 30, "a broken request is still a 400", bad + " of 30");
    var after = await(send(20));
    verdict(
        after.stream().allMatch(Answer::complete),
        "   and gives its place back: 20 searches at once all succeed",
        after.stream().map(Answer::status).toList());
  }

  /** Started with the settings of the learner. */
  static void own(Process modern, String heap) throws Exception {
    verdict(
        "true".equals(env("spring.threads.virtual.enabled")),
        "spring.threads.virtual.enabled=true",
        env("spring.threads.virtual.enabled"));
    var limit = env(LIMIT);
    var connections = env(CONNECTIONS);
    verdict(
        limit != null && connections != null,
        LIMIT + " and " + CONNECTIONS + " are written down",
        LIMIT + "=" + limit + ", " + CONNECTIONS + "=" + connections);
    if (limit == null || connections == null) return;
    int n = Integer.parseInt(limit), max = Integer.parseInt(connections);
    verdict(
        n < max,
        "more connections ("
            + max
            + ") than running searches ("
            + n
            + "), or nobody could ever be told 503",
        "");

    latencyMs = 200;
    long t = System.nanoTime();
    var answers = await(send(n));
    long complete = answers.stream().filter(Answer::complete).count();
    verdict(
        complete == n,
        "your limit of "
            + n
            + " searches at once, suppliers need 200 ms: all complete, took "
            + (System.nanoTime() - t) / 1_000_000
            + " ms",
        complete
            + " complete, "
            + answers.stream().filter(a -> a.status == 200 && !a.complete()).count()
            + " with a missing supplier, "
            + answers.stream().filter(a -> a.status != 200).count()
            + " not 200");
    long rss = 0;
    var many = send(Math.min(1000, 5 * n));
    for (int i = 0; i < 10; i++) {
      rss = Math.max(rss, Proc.rss(modern.pid()));
      Thread.sleep(200);
    }
    var statuses = await(many).stream().map(Answer::status).distinct().sorted().toList();
    verdict(
        statuses.equals(List.of(200, 503)),
        Math.min(1000, 5 * n) + " searches at once: only 200 and 503",
        statuses);
    verdict(
        modern.isAlive() && !Files.readString(log).contains("OutOfMemoryError"),
        "no OutOfMemoryError with -Xmx" + heap,
        "");
    System.out.println(
        "      highest RSS seen "
            + rss
            + " MB with -Xmx"
            + heap
            + ": compare it with the container memory you wrote down");
  }

  /**
   * Two per millisecond: more would overflow the accept queue, and that looks like an error of the
   * service.
   */
  static List<Future<Answer>> send(int n) throws InterruptedException {
    var executor = Executors.newVirtualThreadPerTaskExecutor();
    var pending = new ArrayList<Future<Answer>>();
    for (int i = 0; i < n; i++) {
      pending.add(executor.submit(() -> quote(GOOD)));
      if (i % 2 == 1) Thread.sleep(1);
    }
    executor.shutdown();
    return pending;
  }

  /** Status -1 when there was no answer at all. */
  static List<Answer> await(List<Future<Answer>> pending) throws InterruptedException {
    var answers = new ArrayList<Answer>();
    for (var f : pending)
      try {
        answers.add(f.get());
      } catch (java.util.concurrent.ExecutionException e) {
        answers.add(new Answer(-1, e.getCause().toString(), 0));
      }
    return answers;
  }

  static Answer quote(String body) throws Exception {
    return ask(
        HttpRequest.newBuilder(URI.create(base + "/quotes"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  static Answer get(String path) throws Exception {
    return ask(HttpRequest.newBuilder(URI.create(base + path)));
  }

  static Answer ask(HttpRequest.Builder request) throws Exception {
    long t = System.nanoTime();
    var r =
        client.send(
            request.timeout(java.time.Duration.ofSeconds(20)).build(),
            HttpResponse.BodyHandlers.ofString());
    return new Answer(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
  }

  static String env(String property) throws Exception {
    var m =
        Pattern.compile("\"property\":\\{[^}]*?\"value\":\"?([^\",}]*)")
            .matcher(get("/actuator/env/" + property).body());
    return m.find() ? m.group(1) : null;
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
    s.createContext("/alpha/", x -> answer(x, "{\"offers\":[]}", "application/json"));
    s.createContext("/beta/", x -> answer(x, "{\"items\":[]}", "application/json"));
    s.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    s.start();
    return s;
  }

  static void answer(HttpExchange x, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    try {
      Thread.sleep(latencyMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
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
