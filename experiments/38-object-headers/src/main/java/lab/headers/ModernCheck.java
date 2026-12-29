package lab.headers;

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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;

/// Not an experiment, this checks the exercise. Run it from the root of the repository:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 38-object-headers
/// ```
///
/// It reads `modern/jvm.options`, next to the `target` directory of the jar. Lines it looks for:
///
/// ```
/// # size Offer 100 100          one line per class, header of 12 bytes, then header of 8 bytes
/// # headers: why on or why off
/// -XX:+UseCompactObjectHeaders  or the same with a minus
/// ```
///
/// The sizes are checked with G1 and references of 4 bytes, whatever collector the file chooses.
class ModernCheck {
  static final List<String> CLASSES =
      List.of(
          "Offer", "Quote", "QuoteQuery", "QuoteRow", "OfferRow", "BigDecimal", "LocalDateTime");
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final int REQUESTS = 400;
  static final Pattern FLAG = Pattern.compile("-XX:([+-])UseCompactObjectHeaders");
  static int failed;

  static int run(Path jar) throws Exception {
    boolean finished = false;
    try {
      finished = checks(jar.toAbsolutePath().normalize());
    } catch (Exception e) {
      System.out.println("FAIL  stopped: " + e);
    }
    boolean passed = finished && failed == 0;
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE FAILED");
    return passed ? 0 : 1;
  }

  static boolean checks(Path jar) throws Exception {
    var file = jar.getParent().getParent().resolve("jvm.options");
    verdict(Files.exists(jar), "the jar is there", "run bin/build modern first");
    verdict(Files.exists(file), "modern/jvm.options is there", "nothing, lesson 37 creates it");
    if (failed > 0) return false;
    var lines = Files.readAllLines(file);

    var real = new HashMap<String, List<String>>();
    for (var flag : List.of(Main.OFF, Main.ON))
      realSizes(jar, flag)
          .forEach((name, size) -> real.computeIfAbsent(name, _ -> new ArrayList<>()).add(size));
    for (var name : CLASSES) {
      var written = Pattern.compile("#\\s*size\\s+" + name + "\\s+(\\d+)\\s+(\\d+)\\s*");
      var answer =
          lines.stream()
              .map(l -> written.matcher(l.strip()))
              .filter(m -> m.matches())
              .map(m -> List.of(m.group(1), m.group(2)))
              .findFirst();
      if (!real.containsKey(name)) {
        verdict(false, "# size " + name, "modern has no class of that name");
        continue;
      }
      verdict(
          answer.isPresent() && answer.get().equals(real.get(name)),
          "# size " + name + " is what the JVM says",
          answer.map(a -> a + " is not").orElse("no line for it"));
    }

    // what counts is what java sees: no comments, and the last one wins
    var switches =
        lines.stream()
            .map(l -> l.replaceFirst("#.*", ""))
            .flatMap(l -> FLAG.matcher(l).results())
            .map(m -> m.group(1).equals("+"))
            .toList();
    verdict(
        switches.size() == 1,
        "the switch is written down once, on or off",
        switches.size() + " times");
    verdict(
        lines.stream().anyMatch(l -> l.strip().matches("#\\s*headers:\\s*\\S.{9,}")),
        "a line \"# headers: ...\" says why",
        "none");

    sql("drop database if exists lesson_38", "create database lesson_38");
    var suppliers = suppliers();
    try {
      int port = suppliers.getAddress().getPort();
      try (var modern = new Modern(jar, file, port, List.of())) {
        var effective = modern.jvm.option("UseCompactObjectHeaders");
        verdict(
            !switches.isEmpty() && effective.equals("" + switches.getLast()),
            "java @modern/jvm.options takes it: UseCompactObjectHeaders=" + effective,
            "the file says something else");
        System.out.println(
            "      references of "
                + (modern.jvm.option("UseCompressedOops").equals("true") ? 4 : 8)
                + " bytes with your collector and heap");
      }
      var off = new Main.Samples();
      var on = new Main.Samples();
      for (var flag : List.of(Main.OFF, Main.ON, Main.ON, Main.OFF, Main.OFF, Main.ON))
        measure(jar, file, port, flag, flag.equals(Main.ON) ? on : off);
      System.out.println("      for your decision, modern with your file and the switch forced:");
      for (var metric : off.keySet()) Main.line("     ", metric, off.get(metric), on.get(metric));
    } finally {
      suppliers.stop(0);
      sql("drop database if exists lesson_38");
    }
    return true;
  }

  static void measure(Path jar, Path file, int port, String flag, Main.Samples to)
      throws Exception {
    try (var modern = new Modern(jar, file, port, List.of(flag))) {
      if (!modern.jvm.option("UseCompactObjectHeaders").equals("" + flag.equals(Main.ON)))
        throw new IllegalStateException(flag + " has no effect next to " + file);
      modern.quotes(2 * REQUESTS); // warm up
      var before = modern.jvm.counters();
      modern.quotes(REQUESTS);
      var used = modern.jvm.counters().minus(before);
      to.add("live MB after a full collection", modern.jvm.live().bytes() / 1048576.0);
      to.add("allocated KB per POST /quotes", used.allocated() / 1024.0 / REQUESTS);
      to.add("RSS MB", modern.jvm.rss());
    }
  }

  // ---- real sizes, in a JVM that has the classes of modern

  static java.util.Map<String, String> realSizes(Path jar, String flag) throws Exception {
    var dir = Files.createTempDirectory("lab38");
    try (var zip = new ZipFile(jar.toFile())) {
      var names = new ArrayList<>(List.of("java.math.BigDecimal", "java.time.LocalDateTime"));
      for (var entry : Collections.list(zip.entries())) {
        var name = entry.getName();
        var target = dir.resolve(name).normalize();
        if (entry.isDirectory() || !name.startsWith("BOOT-INF/") || !target.startsWith(dir))
          continue;
        Files.createDirectories(target.getParent());
        try (var in = zip.getInputStream(entry)) {
          Files.copy(in, target);
        }
        var simple = name.replaceFirst(".*/", "").replace(".class", "");
        if (name.startsWith("BOOT-INF/classes/lab/modern/") && CLASSES.contains(simple))
          names.add(name.replace("BOOT-INF/classes/", "").replace(".class", "").replace('/', '.'));
      }
      names.addFirst("guess");
      var classpath = Jvm.JAR + ":" + dir + "/BOOT-INF/classes:" + dir + "/BOOT-INF/lib/*";
      return Jvm.results(classpath, Main.agent(flag), names.toArray(String[]::new)).getFirst();
    } finally {
      try (var files = Files.walk(dir)) {
        for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
  }

  /** The child of realSizes. */
  static void sizes(String[] args) throws Exception {
    var text = new StringBuilder("R");
    for (int i = 1; i < args.length; i++) {
      var c = Class.forName(args[i], false, ModernCheck.class.getClassLoader());
      text.append(' ').append(c.getSimpleName()).append('=').append(Sizes.size(Sizes.create(c)));
    }
    System.out.println(text);
  }

  // ---- modern itself

  static class Modern implements AutoCloseable {
    final Jvm jvm;
    private final HttpClient http =
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final URI quotes;

    Modern(Path jar, Path file, int supplierPort, List<String> more) throws Exception {
      var command = new ArrayList<>(List.of("@" + file));
      command.addAll(more); // after the file, so these win
      command.addAll(
          List.of(
              "-Duser.timezone=Asia/Shanghai",
              "-jar",
              jar.toString(),
              "--server.port=0",
              "--management.server.port=0",
              "--supplier.url=http://127.0.0.1:" + supplierPort,
              "--spring.datasource.url=" + MYSQL + "lesson_38" + OPTIONS,
              "--spring.jpa.hibernate.ddl-auto=create",
              "--management.tracing.export.enabled=false"));
      jvm = new Jvm(command);
      try {
        quotes =
            URI.create(
                "http://127.0.0.1:" + jvm.await("Tomcat started on port (\\d+)") + "/quotes");
        quotes(1);
      } catch (Exception e) {
        close();
        throw e;
      }
    }

    void quotes(int n) throws Exception {
      try (var executor = Executors.newFixedThreadPool(8)) {
        Callable<Integer> one =
            () ->
                http.send(
                        HttpRequest.newBuilder(quotes)
                            .timeout(Duration.ofSeconds(30))
                            .header("Content-Type", "application/json")
                            .POST(
                                HttpRequest.BodyPublishers.ofString(
                                    "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-07-01\",\"adults\":1}"))
                            .build(),
                        HttpResponse.BodyHandlers.ofString())
                    .statusCode();
        for (var f : executor.invokeAll(Collections.nCopies(n, one)))
          if (f.get() != 200) throw new IllegalStateException("POST /quotes answers " + f.get());
      }
    }

    @Override
    public void close() throws Exception {
      http.shutdownNow();
      jvm.close();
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
    server.createContext("/alpha/", x -> answer(x, alpha, "application/json"));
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
