package lab.image;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/// Not an experiment, this checks the exercise. Run it from the root of the repository:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 40-image-release
/// ```
///
/// It uses `modern/Dockerfile` through a script next to it, twice, with two versions of the jar:
///
/// ```
/// modern/build-image.sh JAR TAG   build an image with a trained cache, exit code 0 if it is good
/// ```
///
/// The script finds the database and the suppliers for the training in `SPRING_DATASOURCE_URL`,
/// `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SUPPLIER_URL` and
/// `SPRING_JPA_HIBERNATE_DDL_AUTO`, already with the addresses a container has to use. The database
/// is lesson_40, created and dropped here. `LAB_MEMORY` is the limit for the service, 1g by
/// default.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final String MEMORY = System.getenv().getOrDefault("LAB_MEMORY", "1g");
  static final int SEARCHES = 200;
  static final AtomicInteger searches = new AtomicInteger();

  /** Travels in the URL of the database, so it is where a password would be, but is findable. */
  static final String CANARY = Main.secret();

  static final Pattern PASSWORD =
      Pattern.compile("(?i)(password|passwd|secret|token)[a-z_]*[\"']?\\s*[=:]\\s*[^\\s$]");
  static int failed;
  static Path module;
  static int supplierPort;

  static int run(Path given) throws Exception {
    boolean finished = false;
    HttpServer suppliers = null;
    try {
      var jar = given.toAbsolutePath().normalize();
      module = jar.getParent().getParent();
      verdict(Files.exists(jar), "the jar is there", "nothing, run bin/build modern first");
      for (var name : List.of("Dockerfile", "build-image.sh", "jvm.options"))
        verdict(Files.exists(module.resolve(name)), "modern/" + name + " is there", "nothing");
      if (failed == 0) {
        // also after Ctrl-C: the containers of the script, then the database they use
        Docker.before = () -> Docker.containers.addAll(leftovers());
        Docker.after = () -> sql("drop database if exists lesson_40");
        sql("drop database if exists lesson_40", "create database lesson_40");
        suppliers = suppliers();
        supplierPort = suppliers.getAddress().getPort();
        finished = checks(jar);
      }
    } catch (Exception e) {
      System.out.println("FAIL  stopped: " + e);
    } finally {
      if (suppliers != null) suppliers.stop(0);
    }
    boolean passed = finished && failed == 0;
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE FAILED");
    return passed ? 0 : 1;
  }

  static boolean checks(Path jar) throws Exception {
    var from =
        Files.readAllLines(module.resolve("Dockerfile")).stream().collect(Collectors.joining("\n"));
    verdict(
        from.matches("(?s).*@sha256:[0-9a-f]{64}.*"),
        "the base image is pinned by its digest, the cache only fits this one JVM",
        "no @sha256: in the Dockerfile");

    // a training run that cannot start still leaves a cache, so the script has to notice
    var bad = Docker.image("untrained");
    try (var p = script(jar, bad, false)) {
      boolean ended = p.ended(180);
      verdict(
          ended && p.process.exitValue() != 0 && !exists(bad),
          "build-image.sh fails and leaves no image if the training cannot reach the database",
          ended ? "exit code " + p.process.exitValue() : "it still runs after 3 min");
    }

    var one = Docker.image("one");
    var first = version(jar, "one");
    searches.set(0);
    if (!build(first, one)) return false;
    verdict(
        searches.get() >= SEARCHES,
        "training sent at least " + SEARCHES + " searches",
        searches.get());
    var left = leftovers();
    verdict(left.isEmpty(), "no container of the training is left", left);

    var user = Docker.run("image", "inspect", "-f", "{{.Config.User}}", one);
    verdict(
        user.matches("[1-9]\\d*(:\\d+)?"),
        "USER is a number other than 0, so that Kubernetes can check it",
        user.isEmpty() ? "nothing, so root" : user);

    boolean strict = strict(one, "the cache fits the image, strict mode starts");
    if (!strict) return false;

    try (var box = service("default", one, "")) {
      boolean up = ready(box);
      verdict(up, "the image starts as it is", box.p.tail());
      if (!up) return false;
      var command = List.of(box.exec("cat", "/proc/1/cmdline").split("\0"));
      verdict(command.getFirst().endsWith("java"), "process 1 is java", String.join(" ", command));
      verdict(
          String.join(" ", command).contains("-XX:AOTCache="),
          "it is started with the cache",
          String.join(" ", command));
      verdict(
          !String.join(" ", command).contains("-XX:AOTMode=on"),
          "not in strict mode: a bad cache must not stop the service",
          "AOTMode=on");
      var uid = box.exec("sh", "-c", "grep ^Uid: /proc/1/status").split("\\s+")[1];
      verdict(!uid.equals("0"), "process 1 is not root: " + uid, uid);
      for (int i = 0; i < 300; i++) ready(box);
      var own = box.exec("grep", "^anon ", "/sys/fs/cgroup/memory.stat").replace("anon ", "");
      System.out.printf(
          "      not judged: %.0f MB of own memory after 300 searches, the limit is %.0f MB%n",
          Main.mb(Long.parseLong(own)),
          Main.mb(Long.parseLong(Docker.inspect(box.name, ".HostConfig.Memory"))));
      var stopped = box.stop(10);
      verdict(
          stopped.exit() == 143 && stopped.seconds() < 9,
          "docker stop ends it in good order, exit code 143 after %.1f s"
              .formatted(stopped.seconds()),
          "exit code %d after %.1f s".formatted(stopped.exit(), stopped.seconds()));
      verdict(
          box.p.lines().stream().noneMatch(l -> l.contains("[aot]")),
          "no complaint about the cache in the log",
          "a line with [aot]");
    }

    var base = Docker.layers(Main.baseImage()).size();
    var where = new ArrayList<String>();
    var layers =
        Layer.of(
            one,
            (id, bytes) -> {
              if (Main.found(bytes, CANARY)) where.add("layer " + id.substring(7, 19));
            });
    var config = Docker.run("image", "inspect", "-f", "{{json .Config}}", one);
    var history = Docker.run("history", "--no-trunc", "--format", "{{.CreatedBy}}", one);
    for (var text : Map.of("config", config, "history", history).entrySet()) {
      if (text.getValue().contains(CANARY)) where.add(text.getKey());
      if (PASSWORD.matcher(text.getValue()).find()) where.add("a password in " + text.getKey());
    }
    verdict(
        where.isEmpty(),
        "no trace of the training database in config, history, layers and the cache",
        where);
    if (packagedPassword(first))
      System.out.println(
          "      not judged: application.yml in the jar has a password. Here it is the public one of"
              + " the lab, in production it must come from outside.");

    var two = Docker.image("two");
    if (!build(version(jar, "two"), two)) return false;
    strict(two, "version 2 has a new cache, strict mode starts");
    var caches = caches(layers);
    verdict(
        !caches.isEmpty() && Collections.disjoint(caches, caches(Layer.of(two))),
        "the cache file is another one, so it was trained again",
        caches.isEmpty() ? "no .aot file" : "the same file");
    var libraries = layers.stream().filter(l -> jars(l) > 10).toList();
    var after = new HashSet<>(Docker.layers(two));
    boolean same = libraries.stream().allMatch(l -> after.contains(l.id()));
    var contents = Layer.of(two).stream().map(ModernCheck::contents).toList();
    verdict(
        !libraries.isEmpty() && libraries.stream().allMatch(l -> contents.contains(contents(l))),
        "the layer with the libraries is the same in version 2",
        libraries.isEmpty() ? "no layer with library jars" : "another one");
    if (!same)
      System.out.println(
          "      not judged: the files are the same, but not the times, so it would be pushed again."
              + " Built without the cache, or Docker took a layer of an earlier build.");
    int own = layers.size() - base;
    System.out.printf(
        "      above the first %d layers: %.1f MB gzipped in %d layers%n",
        base, Main.mb(Main.gzip(layers.subList(base, layers.size()))), own);
    Main.push(
        "      pushed for version 2",
        new Docker.Built(one, 0, List.of()),
        new Docker.Built(two, 0, List.of()));
    return true;
  }

  static List<Long> caches(List<Layer> layers) {
    return layers.stream()
        .flatMap(l -> l.files().entrySet().stream())
        .filter(e -> e.getKey().endsWith(".aot"))
        .map(e -> e.getValue().crc())
        .toList();
  }

  /** Names and checksums, without the times. */
  static Map<String, Long> contents(Layer layer) {
    var contents = new HashMap<String, Long>();
    layer.files().forEach((name, file) -> contents.put(name, file.crc()));
    return contents;
  }

  static long jars(Layer layer) {
    return layer.files().keySet().stream().filter(n -> n.endsWith(".jar")).count();
  }

  static boolean strict(String image, String what) throws Exception {
    var options = Main.STRICT + " -XX:+PrintFlagsFinal -Xlog:class+load:file=" + Box.CLASS_LOG;
    try (var box = service("strict", image, options)) {
      boolean up = ready(box);
      verdict(up, what, box.p.tail());
      if (!up) return false;
      var sources = box.sources();
      System.out.println("      " + sources);
      verdict(
          sources.appCached() > sources.appOther(),
          "most library and application classes come from the cache",
          sources);
      long heap =
          box.p.lines().stream()
              .filter(l -> l.contains(" MaxHeapSize "))
              .mapToLong(l -> Long.parseLong(l.replaceFirst(".*= (\\d+).*", "$1")))
              .findFirst()
              .orElseThrow();
      long limit = Long.parseLong(Docker.inspect(box.name, ".HostConfig.Memory"));
      verdict(
          heap <= limit * 3 / 4,
          "the heap is at most 75%% of the container: %.0f of %.0f MB"
              .formatted(Main.mb(heap), Main.mb(limit)),
          "%.0f of %.0f MB".formatted(Main.mb(heap), Main.mb(limit)));
      return true;
    }
  }

  static Box service(String label, String image, String jvm) throws Exception {
    var options = Box.limits("2", MEMORY, "-p", "127.0.0.1::8080");
    environment(true).forEach((k, v) -> options.addAll(List.of("-e", k + "=" + v)));
    options.addAll(List.of("-e", "SERVER_PORT=8080", "-e", "MANAGEMENT_SERVER_PORT=8080"));
    if (!jvm.isEmpty()) options.addAll(List.of("-e", "JAVA_TOOL_OPTIONS=" + jvm));
    var box = new Box(label, image, options);
    box.p.drain();
    return box;
  }

  /** What a container has to use: 127.0.0.1 would be the container itself. */
  static Map<String, String> environment(boolean database) {
    var all = new HashMap<String, String>();
    var url = MYSQL.replace("127.0.0.1", "host.docker.internal") + "lesson_40" + OPTIONS;
    if (!database) url = url.replace(":13306", ":1");
    all.put("SPRING_DATASOURCE_URL", url + "&connectionAttributes=canary:" + CANARY);
    all.put("SPRING_DATASOURCE_USERNAME", "root");
    all.put("SPRING_DATASOURCE_PASSWORD", "lab");
    all.put("SPRING_JPA_HIBERNATE_DDL_AUTO", "update");
    all.put("SUPPLIER_URL", "http://host.docker.internal:" + supplierPort);
    all.put("MANAGEMENT_TRACING_EXPORT_ENABLED", "false");
    return all;
  }

  static Proc script(Path jar, String tag, boolean database) throws Exception {
    return new Proc(
        null,
        environment(database),
        List.of("bash", module.resolve("build-image.sh").toString(), jar.toString(), tag));
  }

  static boolean build(Path jar, String tag) throws Exception {
    try (var p = script(jar, tag, true)) {
      boolean ended = p.ended(300);
      boolean ok = ended && p.process.exitValue() == 0 && exists(tag);
      verdict(
          ok,
          "build-image.sh makes an image from %s, in %.0f s"
              .formatted(jar.getParent().getFileName(), (System.nanoTime() - p.started) / 1e9),
          (ended ? "exit code " + p.process.exitValue() : "still running after 5 min") + p.tail());
      return ok;
    }
  }

  static boolean exists(String tag) throws Exception {
    return !Docker.run("images", "-q", tag).isEmpty();
  }

  /** Containers that know our canary, whatever the script called them. */
  static List<String> leftovers() throws Exception {
    var found = new ArrayList<String>();
    for (var id : Docker.run("ps", "-aq").split("\\s+")) {
      try {
        if (!id.isEmpty() && Docker.inspect(id, "json .Config.Env").contains(CANARY))
          found.add(Docker.inspect(id, ".Name").substring(1));
      } catch (IllegalStateException e) {
        /* somebody else's, gone in the meantime */
      }
    }
    return found;
  }

  /** The jar of the exercise with one more file among its classes, as after a small change. */
  static Path version(Path jar, String name) throws Exception {
    var to = Files.createDirectory(Main.tmp.resolve(name)).resolve(jar.getFileName());
    try (var zip = new ZipFile(jar.toFile());
        var out = new ZipOutputStream(Files.newOutputStream(to))) {
      for (var entry : Collections.list(zip.entries()))
        Main.put(out, entry, zip.getInputStream(entry).readAllBytes());
      out.putNextEntry(new ZipEntry("BOOT-INF/classes/version-" + name + ".txt"));
    }
    return to;
  }

  static boolean packagedPassword(Path jar) throws Exception {
    try (var zip = new ZipFile(jar.toFile())) {
      for (var entry : Collections.list(zip.entries()))
        if (entry.getName().matches("BOOT-INF/classes/application[^/]*\\.(yml|yaml|properties)")
            && PASSWORD
                .matcher(
                    new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8))
                .find()) return true;
    }
    return false;
  }

  static final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  /** Asks until a search is answered. */
  static boolean ready(Box box) throws Exception {
    int port = 0;
    for (int i = 0; i < 1200 && box.p.process.isAlive(); i++) {
      try {
        if (port == 0) port = box.port();
        var request =
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-07-01\",\"adults\":1}"))
                .build();
        if (http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200)
          return true;
      } catch (IOException | IllegalStateException e) {
        /* not yet */
      }
      Thread.sleep(50);
    }
    return false;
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
