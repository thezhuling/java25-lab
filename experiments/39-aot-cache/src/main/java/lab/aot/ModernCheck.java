package lab.aot;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/// Not an experiment, this checks the exercise. Run it from the root of the repository:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 39-aot-cache
/// ```
///
/// It calls two scripts next to the `target` directory of the jar, always in the root:
///
/// ```
/// modern/train.sh DIR   extract modern.jar into DIR, train, leave DIR/modern.aot
/// modern/run.sh DIR     start what is in DIR
/// ```
///
/// Both get `SERVER_PORT`, `SUPPLIER_URL` and `SPRING_DATASOURCE_URL` from the environment, which
/// Spring reads by itself. The database is lesson_39, created and dropped here.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int SEARCHES = 200;
  static final AtomicInteger searches = new AtomicInteger();
  static int failed;

  static Path root, module, options;
  static int supplierPort;

  static int run(Path given) throws Exception {
    boolean finished = false;
    HttpServer suppliers = null;
    try {
      var jar = given.toAbsolutePath().normalize();
      module = jar.getParent().getParent();
      options = module.resolve("jvm.options");
      root = Main.JAR.toRealPath().getParent().getParent().getParent().getParent();
      verdict(Files.exists(jar), "the jar is there", "nothing, run bin/build modern first");
      for (var name : List.of("jvm.options", "train.sh", "run.sh"))
        verdict(Files.exists(module.resolve(name)), "modern/" + name + " is there", "nothing");
      if (failed == 0) {
        sql("drop database if exists lesson_39", "create database lesson_39");
        suppliers = suppliers();
        supplierPort = suppliers.getAddress().getPort();
        finished = checks();
      }
    } catch (Exception e) {
      System.out.println("FAIL  stopped: " + e);
    } finally {
      if (suppliers != null) {
        suppliers.stop(0);
        sql("drop database if exists lesson_39");
      }
    }
    boolean passed = finished && failed == 0;
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE FAILED");
    return passed ? 0 : 1;
  }

  static boolean checks() throws Exception {
    verdict(
        Files.readAllLines(options).stream()
            .map(l -> l.replaceFirst("#.*", ""))
            .noneMatch(l -> l.contains("-XX:AOT")),
        "no AOT options in jvm.options, training and running need different ones",
        "some");

    // a training run writes rows, so it must not fall back to the database of application.yml
    var guarded = Main.tmp.resolve("guarded");
    try (var p = script("train.sh", guarded, freePort(), false)) {
      boolean ended = p.process.waitFor(20, TimeUnit.SECONDS);
      verdict(
          ended && p.process.exitValue() != 0 && !Files.exists(guarded.resolve("modern.aot")),
          "train.sh refuses to run without SPRING_DATASOURCE_URL",
          ended ? "exit code " + p.process.exitValue() : "it still runs after 20 s");
      kill(p);
    }

    var dir = Main.tmp.resolve("release");
    searches.set(0);
    long start = System.nanoTime();
    try (var p = script("train.sh", dir, freePort(), true)) {
      boolean ended = p.process.waitFor(3, TimeUnit.MINUTES);
      if (!ended) kill(p);
      p.end();
      boolean ok = ended && p.process.exitValue() == 0;
      verdict(ok, "train.sh ends with exit code 0", ended ? tail(p) : "still running after 3 min");
      if (!ok) return false;
    }
    System.out.printf("      training took %.1f s%n", (System.nanoTime() - start) / 1e9);
    verdict(
        searches.get() >= SEARCHES,
        "training sent at least " + SEARCHES + " searches",
        searches.get());
    var jar = dir.resolve("modern.jar");
    var cache = dir.resolve("modern.aot");
    boolean complete =
        Files.exists(jar) && Files.isDirectory(dir.resolve("lib")) && Files.exists(cache);
    verdict(complete, "DIR has modern.jar, lib/ and modern.aot", "not all of them");
    if (!complete) return false;
    System.out.printf("      cache %.1f MB%n", Main.mb(cache));
    verdict(
        ProcessHandle.allProcesses()
            .noneMatch(h -> h.info().commandLine().orElse("").contains(dir.toString())),
        "the training run has ended",
        "a process that still uses " + dir.getFileName());

    // strict: the JVM refuses to start if it cannot use the cache
    var log = Files.createTempFile(Main.tmp, "classes", ".log");
    Map<String, String> expected;
    int port = freePort();
    try (var p =
        new Proc(
            root,
            environment(port, true),
            java(cache, jar, Main.STRICT, "-Xlog:class+load:file=" + log))) {
      boolean up = ready(p, port);
      verdict(up, "the cache fits modern/jvm.options in strict mode", tail(p));
      if (!up) return false;
      expected = flags(p);
      kill(p);
    }
    var sources = Main.sources(log);
    System.out.println("      " + sources);
    verdict(
        sources.appCached() > sources.appOther(),
        "most library and application classes come from it",
        sources);

    port = freePort();
    try (var p = script("run.sh", dir, port, true)) {
      boolean up = ready(p, port);
      verdict(up, "run.sh starts modern", tail(p));
      if (!up) return false;
      var flags = flags(p);
      verdict(
          !flags.isEmpty(), "run.sh uses exec, so SIGTERM reaches the JVM", "the pid is no JVM");
      if (flags.isEmpty()) return false;
      verdict(
          flags.getOrDefault("AOTCache", "").endsWith("modern.aot"),
          "run.sh uses the cache",
          "AOTCache=" + flags.get("AOTCache"));
      verdict(
          !"on".equals(flags.get("AOTMode")),
          "run.sh does not use strict mode: a bad cache must not stop the service",
          "AOTMode=on");
      for (var name : List.of("AOTCache", "AOTMode")) {
        flags.remove(name);
        expected.remove(name);
      }
      verdict(
          flags.equals(expected),
          "run.sh uses modern/jvm.options: " + flags,
          flags + " instead of " + expected);
      kill(p);
    }

    Main.touch(jar);
    port = freePort();
    try (var p = script("run.sh", dir, port, true)) {
      boolean up = ready(p, port);
      verdict(
          up && p.output.stream().anyMatch(l -> l.contains("[aot]")),
          "after the jar was touched, run.sh still starts, and the log says that the cache is lost",
          up ? "no such line" : tail(p));
      kill(p);
    }
    Files.setLastModifiedTime(
        jar,
        java.nio.file.attribute.FileTime.fromMillis(
            Files.getLastModifiedTime(jar).toMillis() - 60_000));

    var with = new ArrayList<Long>();
    var without = new ArrayList<Long>();
    for (int i = 0; i < 3; i++) {
      without.add(start(java(null, jar)));
      with.add(start(java(cache, jar, Main.STRICT)));
    }
    System.out.println("      not judged, ms from process start to the first answered search:");
    System.out.println("      extracted without cache " + without + ", with your cache " + with);
    return true;
  }

  static List<String> java(Path cache, Path jar, String... more) {
    var command = new ArrayList<>(List.of(Main.HOME.resolve("bin/java").toString(), "@" + options));
    if (cache != null) command.add("-XX:AOTCache=" + cache);
    command.addAll(List.of(more));
    command.addAll(List.of("-jar", jar.toString()));
    return command;
  }

  static long start(List<String> command) throws Exception {
    int port = freePort();
    try (var p = new Proc(root, environment(port, true), command)) {
      if (!ready(p, port)) throw new IllegalStateException(tail(p));
      long ms = (System.nanoTime() - p.started) / 1_000_000;
      kill(p);
      return ms;
    }
  }

  static Map<String, String> environment(int port, boolean database) {
    var all = new HashMap<String, String>();
    all.put("PATH", Main.HOME.resolve("bin") + ":" + System.getenv("PATH"));
    all.put("JAVA_HOME", Main.HOME.toString());
    all.put("JAVA25_HOME", Main.HOME.toString());
    all.put("SERVER_PORT", "" + port);
    all.put("MANAGEMENT_SERVER_PORT", "" + port); // the same one
    all.put("SUPPLIER_URL", "http://127.0.0.1:" + supplierPort);
    all.put("MANAGEMENT_TRACING_EXPORT_ENABLED", "false");
    if (database) {
      all.put("SPRING_DATASOURCE_URL", MYSQL + "lesson_39" + OPTIONS);
      all.put("SPRING_JPA_HIBERNATE_DDL_AUTO", "update");
    } else
      all.put("SPRING_DATASOURCE_PASSWORD", "wrong"); // so a script without a guard harms nothing
    return all;
  }

  static Proc script(String name, Path dir, int port, boolean database) throws Exception {
    var p =
        new Proc(
            root,
            environment(port, database),
            List.of("bash", module.resolve(name).toString(), dir.toString()));
    p.drain();
    return p;
  }

  /** The script and everything it started. */
  static void kill(Proc p) throws Exception {
    var children = p.process.descendants().toList();
    p.process.toHandle().destroyForcibly();
    children.forEach(ProcessHandle::destroyForcibly);
    for (var c : children) c.onExit().get(10, TimeUnit.SECONDS);
    p.process.waitFor();
  }

  static final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  /** Asks until a search is answered. */
  static boolean ready(Proc p, int port) throws Exception {
    p.drain();
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes"))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-07-01\",\"adults\":1}"))
            .build();
    for (int i = 0; i < 3000 && p.process.isAlive(); i++) {
      try {
        int status = http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
        if (status == 200) return true;
      } catch (IOException e) {
        /* not yet */
      }
      Thread.sleep(20);
    }
    return false;
  }

  static Map<String, String> flags(Proc p) throws Exception {
    var flags = new java.util.TreeMap<String, String>();
    try (var jcmd =
        new Proc(
            null,
            List.of(
                Main.HOME.resolve("bin/jcmd").toString(),
                "" + p.process.pid(),
                "VM.flags",
                "-all"))) {
      jcmd.end();
      for (var line : jcmd.output) {
        var words = line.strip().split("\\s+", 5);
        if (words.length < 4 || !words[2].equals("=")) continue;
        boolean gc = words[1].matches("Use(G1|Z|Serial|Parallel|Shenandoah)GC");
        if (gc && words[3].equals("true")
            || List.of("AOTCache", "AOTMode", "MaxHeapSize", "UseCompactObjectHeaders")
                .contains(words[1])) flags.put(words[1], words[3]);
      }
    }
    return flags;
  }

  static String tail(Proc p) {
    synchronized (p.output) {
      var lines = p.output;
      return "\n        "
          + String.join("\n        ", lines.subList(Math.max(0, lines.size() - 12), lines.size()));
    }
  }

  static int freePort() throws IOException {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  static HttpServer suppliers() throws IOException {
    var alpha =
        IntStream.range(0, 30)
            .mapToObj(i ->
                "{\"flightNo\":\"XA%d\",\"carrier\":\"Demo Air\",\"cabin\":\"ECONOMY\",\"price\":%d.50,\"currency\":\"CNY\",\"baggage\":\"20kg\",\"departAt\":\"2031-07-01T08:30:00\",\"validUntil\":\"2031-07-01T00:00:00+08:00\"}"
                    .formatted(100 + i, 500 + i))
            .collect(Collectors.joining(",", "{\"offers\":[", "]}"));
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1024);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/alpha/",
        x -> {
          searches.incrementAndGet();
          answer(x, alpha, "application/json");
        });
    server.createContext("/beta/", x -> answer(x, "{\"items\":[]}", "application/json"));
    server.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    server.start();
    return server;
  }

  static void answer(HttpExchange x, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    var bytes = body.getBytes(StandardCharsets.UTF_8);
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
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : ", saw: " + seen));
  }
}
