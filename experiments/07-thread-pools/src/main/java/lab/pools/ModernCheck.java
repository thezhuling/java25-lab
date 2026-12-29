package lab.pools;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 07-thread-pools
/// ```
///
/// Starts modern on a random port against suppliers that count, sends 100 searches at once (300
/// supplier calls), and does that with supplier.max-concurrency=48 and =1000. Needs the MySQL of
/// bin/up. LAB_CHECK_ARGS go to modern.
class ModernCheck {
  static final int SEARCHES = 100, LATENCY_MS = 200;
  static final AtomicInteger now = new AtomicInteger(), max = new AtomicInteger();
  static int broken;
  static final Map<String, AtomicInteger> perSupplier =
      Map.of(
          "alpha", new AtomicInteger(), "beta", new AtomicInteger(), "gamma", new AtomicInteger());
  static final Map<String, Integer> perSupplierMax = new TreeMap<>();

  static void run(Path jar) throws Exception {
    var suppliers = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4096);
    suppliers.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    suppliers.createContext(
        "/alpha/", x -> answer(x, "alpha", "{\"offers\":[]}", "application/json"));
    suppliers.createContext("/beta/", x -> answer(x, "beta", "{\"items\":[]}", "application/json"));
    suppliers.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "gamma",
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    suppliers.start();
    try {
      int with = shoot(jar, suppliers.getAddress().getPort(), 48);
      int without = shoot(jar, suppliers.getAddress().getPort(), 1000);
      System.out.println(
          verdict(
              with == 48,
              "with supplier.max-concurrency=48 the suppliers see exactly 48 calls at a time"));
      System.out.println(
          verdict(
              without > 200,
              "with 1000 they see more than 200, so it is this setting that limits, not a pool"));
      System.out.println(
          verdict(
              broken == 0, "every search was answered with 200 and three usable supplier results"));
    } finally {
      suppliers.stop(0);
    }
  }

  static String verdict(boolean ok, String what) {
    return (ok ? "ok      " : "FAILED  ") + what;
  }

  static int shoot(Path jar, int supplierPort, int limit) throws Exception {
    max.set(0);
    perSupplierMax.clear();
    var log = Files.createTempFile("modern", ".log");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--supplier.url=http://127.0.0.1:" + supplierPort,
                "--supplier.max-concurrency=" + limit));
    var extra = System.getenv("LAB_CHECK_ARGS");
    if (extra != null) command.addAll(List.of(extra.strip().split("\\s+")));
    var modern =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(modern, log) + "/quotes"))
              .header("Content-Type", "application/json")
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":1}"))
              .build();
      var answers = new ArrayList<Future<HttpResponse<String>>>();
      for (int i = 0; i < SEARCHES; i++)
        answers.add(
            executor.submit(() -> client.send(request, HttpResponse.BodyHandlers.ofString())));
      int notOk = 0, failed = 0;
      for (var a : answers) {
        if (a.get().statusCode() != 200) notOk++;
        failed +=
            (int) Pattern.compile("FAILED|RATE_LIMITED").matcher(a.get().body()).results().count();
      }
      System.out.printf(
          "supplier.max-concurrency=%-5d highest concurrency at the suppliers %3d %s, searches"
              + " without 200: %d, failed supplier results: %d%n",
          limit, max.get(), perSupplierMax, notOk, failed);
      broken += notOk + failed;
      return max.get();
    } finally {
      modern.destroy();
      modern.waitFor();
      Files.delete(log);
    }
  }

  static int port(Process modern, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return Integer.parseInt(m.group(1));
      if (!modern.isAlive()) break;
      Thread.sleep(200);
    }
    throw new IllegalStateException("modern did not start, is MySQL up?\n" + Files.readString(log));
  }

  static void answer(HttpExchange x, String name, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    int mine = perSupplier.get(name).incrementAndGet();
    max.accumulateAndGet(now.incrementAndGet(), Math::max);
    synchronized (perSupplierMax) {
      perSupplierMax.merge(name, mine, Math::max);
    }
    try {
      Thread.sleep(LATENCY_MS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    now.decrementAndGet(); // before the answer goes out, or the next call could be counted
    // together with this one
    perSupplier.get(name).decrementAndGet();
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(200, body.length());
    x.getResponseBody().write(body.getBytes());
    x.close();
  }
}
