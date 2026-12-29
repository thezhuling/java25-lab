package lab.gc;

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
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 37-gc
/// ```
///
/// Starts modern with `java @modern/jvm.options` in the root of the repository, on a random port,
/// with its own database lesson_37 in the MySQL of bin/up, dropped afterwards. Suppliers answer
/// with 300 KB each. It does not judge which collector was chosen, only that the file says so and
/// that it works.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/";
  static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int CLIENTS = 32;
  static final int SECONDS = 20;
  static final int COLLECTIONS = 10;
  static final String PAD = "x".repeat(300_000);
  static final String JCMD = Path.of(System.getProperty("java.home"), "bin/jcmd").toString();

  static int failed;

  static void run(Path jar) throws Exception {
    failed = 1; // until the last check is done, so that an exception never looks like a pass
    HttpServer suppliers = null;
    boolean database = false;
    Path out = Files.createTempFile("modern", ".log");
    try {
      jar = jar.toRealPath();
      var module = jar.getParent().getParent();
      // root/experiments/37-gc/target/gc.jar; modern itself may be a copy somewhere else
      var root = Child.JAR.toRealPath().getParent().getParent().getParent().getParent();
      if (written(module.resolve("jvm.options"))) {
        sql("drop database if exists lesson_37", "create database lesson_37");
        database = true;
        suppliers = suppliers();
        int port = suppliers.getAddress().getPort();
        if (start(root, module.resolve("jvm.options"), jar, port, out)) failed--;
      }
    } finally {
      if (database) sql("drop database if exists lesson_37");
      if (suppliers != null) suppliers.stop(0);
      Files.delete(out);
      System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
    }
    System.exit(failed == 0 ? 0 : 1);
  }

  /** What can be read in the file. Everything about its effect is asked from the running JVM. */
  static boolean written(Path file) throws IOException {
    boolean exists = Files.exists(file);
    verdict(exists, "modern/jvm.options exists", file.getFileName() + " not found");
    if (!exists) return false;
    var options =
        Files.readAllLines(file).stream()
            .map(l -> l.replaceAll("#.*", "").strip())
            .filter(l -> !l.isEmpty())
            .toList();
    options.forEach(o -> System.out.println("      | " + o));
    verdict(
        options.stream().noneMatch(o -> o.matches(".*(=|\\s)/.*|.*/(Users|home)/.*")),
        "no absolute path, the file has to work on every machine",
        "");
    verdict(
        options.stream().noneMatch(o -> o.matches(".*(-XX:AOT|SharedArchiveFile).*")),
        "no AOT options, they belong to lesson 39",
        "");
    // this machine is small, do not even start with more
    var heap =
        options.stream()
            .map(Pattern.compile("(?i).*(?:-Xmx|MaxHeapSize=)(\\d+)([kmg]?)\\b.*")::matcher)
            .filter(m -> m.matches())
            .mapToLong(m ->
                Long.parseLong(m.group(1))
                    << switch (m.group(2).toLowerCase()) {
                      case "k" -> 10;
                      case "m" -> 20;
                      case "g" -> 30;
                      default -> 0;
                    })
            .max();
    boolean fits = heap.isPresent() && heap.getAsLong() <= 2L << 30;
    verdict(fits, "the file sets the largest heap, 2 GB at most", heap.isPresent() ? heap : "none");
    return fits;
  }

  static boolean start(Path root, Path file, Path jar, int supplierPort, Path out)
      throws Exception {
    var builder =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "@" + root.relativize(file),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--supplier.url=http://127.0.0.1:" + supplierPort,
                "--spring.datasource.url=" + MYSQL + "lesson_37" + OPTIONS,
                "--spring.jpa.hibernate.ddl-auto=create",
                "--management.tracing.export.enabled=false")
            .directory(root.toFile())
            .redirectErrorStream(true)
            .redirectOutput(out.toFile());
    // only the file may set options
    builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"));
    var modern = builder.start();
    var hook = new Thread(modern::destroyForcibly);
    Runtime.getRuntime().addShutdownHook(hook);
    try {
      var port = port(modern, out);
      var lines = Files.readAllLines(out);
      verdict(
          port != null,
          "java @" + root.relativize(file) + " starts modern",
          "\n        "
              + String.join(
                  "\n        ", lines.subList(Math.max(0, lines.size() - 12), lines.size())));
      if (port == null) return false;
      effective("" + modern.pid());
      var log = gcLog("" + modern.pid(), root);
      load(modern, port, log, out);
      return true;
    } finally {
      modern.destroyForcibly().waitFor();
      Runtime.getRuntime().removeShutdownHook(hook);
    }
  }

  static void effective(String pid) {
    var flags = Machine.run(JCMD, pid, "VM.flags", "-all");
    var collectors =
        flags
            .lines()
            .filter(l ->
                l.matches("\\s*bool Use(Serial|Parallel|G1|Z|Shenandoah|Epsilon)GC\\s+=\\s*true.*"))
            .toList();
    verdict(
        collectors.size() == 1 && collectors.getFirst().contains("{command line}"),
        "the collector in use was written down, not picked by the JVM",
        collectors.stream().map(l -> l.strip().replaceAll("\\s+", " ")).toList());
    verdict(
        flags.lines().anyMatch(l -> l.matches(".*\\bMaxHeapSize\\b.*\\{command line}.*")),
        "so was the largest heap",
        "");
    var heap = Machine.run(JCMD, pid, "GC.heap_info").lines().skip(1).findFirst().orElse("?");
    System.out.println("      the running heap says: " + heap.strip());
  }

  /** The file the JVM really writes to, or null. */
  static Path gcLog(String pid, Path root) {
    var list = Machine.run(JCMD, pid, "VM.log", "list");
    // " #2: file=runs/gc.log all=off,gc*=info uptime,level,tags filecount=5,filesize=20480K,..."
    var line =
        list.lines()
            .filter(l -> l.matches("\\s*#\\d+: \"?file=.*"))
            .filter(l -> l.matches(".*\\bgc\\S*=(info|debug|trace).*"))
            .findFirst()
            .orElse("");
    var name = Pattern.compile("file=([^\\s\"]+)").matcher(line);
    var path = name.find() ? root.resolve(name.group(1)).normalize() : null;
    verdict(
        path != null && path.startsWith(root.resolve("runs")) && Files.exists(path),
        "a GC log is being written below runs/",
        line.isEmpty() ? "no gc output in VM.log list" : line);
    var count = Pattern.compile("filecount=(\\d+)").matcher(line);
    verdict(count.find() && Integer.parseInt(count.group(1)) > 0, "it is rotated", line);
    System.out.println("      | " + line.strip());
    return path;
  }

  static void load(Process modern, int port, Path log, Path out) throws Exception {
    var pauses = Pattern.compile("GC\\((\\d+)\\)");
    long before = log == null ? 0 : last(log, pauses);
    var latencies = new long[400_000];
    var n = new AtomicInteger();
    var bad = new AtomicInteger();
    long rss = 0;
    long end = System.nanoTime() + SECONDS * 1_000_000_000L;
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes"))
              .header("Content-Type", "application/json")
              .timeout(Duration.ofSeconds(20))
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}"))
              .build();
      for (int c = 0; c < CLIENTS; c++)
        threads.submit(() -> {
          while (System.nanoTime() < end) {
            long t = System.nanoTime();
            boolean ok = false;
            try {
              var r = client.send(request, HttpResponse.BodyHandlers.ofString());
              ok = r.statusCode() == 200 && !r.body().contains("FAILED");
            } catch (IOException e) {
              // counted as bad
            }
            if (!ok) bad.incrementAndGet();
            int i = n.getAndIncrement();
            if (i < latencies.length) latencies[i] = System.nanoTime() - t;
          }
          return null;
        });
      while (System.nanoTime() < end) {
        rss = Math.max(rss, Machine.rssMb(modern.pid()));
        Thread.sleep(500);
      }
    }
    int done = Math.min(n.get(), latencies.length);
    var sorted = Arrays.copyOf(latencies, done);
    Arrays.sort(sorted);
    verdict(
        done > 100 && bad.get() == 0,
        CLIENTS + " clients for " + SECONDS + " s: every search is complete",
        bad + " of " + n + " bad");
    verdict(
        modern.isAlive() && !Files.readString(out).contains("OutOfMemoryError"),
        "no OutOfMemoryError",
        "");
    long collections = log == null ? 0 : last(log, pauses) - before;
    verdict(
        collections >= COLLECTIONS,
        "the heap was filled again and again: at least " + COLLECTIONS + " collections in the log",
        collections);
    if (done > 0)
      System.out.printf(
          "      to compare your choices: %d searches, p50 %.1f ms, p99 %.1f ms, slowest %.1f ms,"
              + " %d collections, highest RSS %d MB%n",
          n.get(),
          sorted[done / 2] / 1e6,
          sorted[(int) (done * .99)] / 1e6,
          sorted[done - 1] / 1e6,
          collections,
          rss);
  }

  /** The highest GC(n) in the log and its rotated files. */
  static long last(Path log, Pattern id) throws IOException {
    long last = -1;
    try (var files = Files.list(log.getParent())) {
      for (var f :
          files
              .filter(f -> f.getFileName().toString().startsWith(log.getFileName().toString()))
              .toList()) {
        // files of an earlier run must not count
        if (Files.getLastModifiedTime(f).toMillis()
            < ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli()) continue;
        var m = id.matcher(Files.readString(f));
        while (m.find()) last = Math.max(last, Long.parseLong(m.group(1)));
      }
    }
    return last;
  }

  static Integer port(Process p, Path out) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(out));
      if (m.find()) return Integer.parseInt(m.group(1));
      if (p.waitFor(200, TimeUnit.MILLISECONDS)) return null;
    }
    return null;
  }

  static HttpServer suppliers() throws IOException {
    var s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4096);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    var json = "application/json";
    s.createContext("/alpha/", x -> answer(x, "{\"offers\":[],\"pad\":\"" + PAD + "\"}", json));
    s.createContext("/beta/", x -> answer(x, "{\"items\":[],\"pad\":\"" + PAD + "\"}", json));
    s.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body>"
                    + "<searchResponse xmlns=\"urn:gamma\"></searchResponse></soap:Body><!--"
                    + PAD
                    + "--></soap:Envelope>",
                "text/xml;charset=GB18030"));
    s.start();
    return s;
  }

  static void answer(HttpExchange x, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    var bytes = body.getBytes();
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(200, bytes.length);
    x.getResponseBody().write(bytes);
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
