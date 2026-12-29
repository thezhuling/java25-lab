package lab.retry;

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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 15-retry
/// ```
///
/// Starts modern on a random port against suppliers that fail on purpose and counts the requests
/// they get. Needs the MySQL of bin/up. LAB_CHECK_ARGS go to modern.
class ModernCheck {
  static final int LIMIT = 48;

  /**
   * The status to answer with, given how often this search has asked this supplier; and how long
   * that takes.
   */
  static volatile IntUnaryOperator status = _ -> 200;

  static volatile int latencyMs;

  /** Requests per search and supplier. The departure date tells the searches apart. */
  static final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();

  static final AtomicInteger now = new AtomicInteger(), max = new AtomicInteger();
  static int checks, failed, day;
  static URI quotes;
  static HttpClient client;

  record Answer(int status, List<String> suppliers, List<Integer> requests, long ms) {
    boolean all(String wanted, int times) {
      return status == 200
          && suppliers.equals(List.of(wanted, wanted, wanted))
          && requests.equals(List.of(times, times, times));
    }
  }

  static void run(Path jar) throws Exception {
    var suppliers = suppliers(0);
    int port = suppliers.getAddress().getPort();
    var log = Files.createTempFile("modern", ".log");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--supplier.url=http://127.0.0.1:" + port,
                "--supplier.max-concurrency=" + LIMIT));
    var extra = System.getenv("LAB_CHECK_ARGS");
    if (extra != null) command.addAll(List.of(extra.strip().split("\\s+")));
    var modern =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    try {
      client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
      quotes = URI.create("http://127.0.0.1:" + port(modern, log) + "/quotes");
      for (int i = 0; i < 20; i++) search(); // warm up

      one(
          "a 503, then 200: asked twice, the search is complete",
          n -> n == 1 ? 503 : 200,
          0,
          "NO_OFFERS",
          2);
      one("a 500 every time: asked exactly twice", _ -> 500, 0, "FAILED", 2);
      one("a 429: not repeated, still RATE_LIMITED", _ -> 429, 0, "RATE_LIMITED", 1);
      one("a 400: not repeated", _ -> 400, 0, "FAILED", 1);
      var slow =
          one(
              "no answer for 2.5 s (read timeout is 2 s): not repeated",
              _ -> 200,
              2500,
              "FAILED",
              1);
      check(slow.ms < 3400, "   and the search does not take longer than one read timeout", slow);

      status = _ -> 503;
      latencyMs = 1900;
      var late = search();
      int before = total();
      Thread.sleep(2500);
      check(
          late.status == 200 && late.ms > 3000 && late.ms < 3900,
          "a 503 after 1.9 s, twice: the group timeout of 3.5 s ends the search",
          late);
      check(
          late.requests.equals(List.of(2, 2, 2)) && total() == before,
          "   asked twice, nothing is sent after the search has ended",
          late);

      refused(suppliers, port);
      crowd();
    } catch (Exception e) {
      e.printStackTrace(
          System
              .out); // go on to System.exit, the threads of the suppliers would keep the JVM alive
      failed++;
    } finally {
      modern.destroy();
      modern.waitFor();
      Files.delete(log);
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED, " + failed + " of " + checks);
    System.exit(failed == 0 ? 0 : 1);
  }

  static Answer one(String what, IntUnaryOperator answers, int latency, String wanted, int times)
      throws Exception {
    status = answers;
    latencyMs = latency;
    var a = search();
    check(a.all(wanted, times), what, a);
    return a;
  }

  /**
   * Nobody listens on the port; 100 ms after the search was sent the suppliers are back. Only a
   * later retry can reach them.
   */
  static void refused(HttpServer suppliers, int port) throws Exception {
    status = _ -> 200;
    latencyMs = 0;
    boolean good = true;
    Answer a = null;
    for (int i = 0; i < 3 && good; i++) {
      suppliers.stop(0);
      if (i == 0) search(); // the first refusal is slower
      var starter = Executors.newSingleThreadScheduledExecutor();
      var back = starter.schedule(() -> suppliers(port), 100, TimeUnit.MILLISECONDS);
      a = search();
      suppliers = back.get();
      starter.shutdown();
      good = a.all("NO_OFFERS", 1);
    }
    check(
        good,
        "connection refused, 100 ms later the suppliers are back: the retry reaches them (3 times)",
        a);
  }

  static void crowd() throws Exception {
    status = n -> n == 1 ? 503 : 200;
    latencyMs = 100;
    max.set(0);
    boolean good = true;
    Answer bad = null;
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var answers = new ArrayList<Future<Answer>>();
      for (int i = 0; i < 60; i++) answers.add(executor.submit(ModernCheck::search));
      for (var f : answers)
        if (!f.get().all("NO_OFFERS", 2)) {
          good = false;
          bad = f.get();
        }
    }
    check(
        good,
        "60 searches at once, every first request fails: all complete, asked twice each",
        bad);
    check(
        max.get() <= LIMIT && max.get() > LIMIT / 2,
        "   and the suppliers never see more than "
            + LIMIT
            + " requests at a time, saw "
            + max.get(),
        null);
  }

  static void check(boolean ok, String what, Answer seen) {
    checks++;
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok      " : "FAILED  ") + what + (ok || seen == null ? "" : ", saw " + seen));
  }

  static Answer search() throws Exception {
    String date;
    synchronized (ModernCheck.class) {
      date = LocalDate.of(2027, 3, 1).plusDays(day++).toString();
    }
    var request =
        HttpRequest.newBuilder(quotes)
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\""
                        + date
                        + "\",\"adults\":1}"))
            .build();
    long t = System.nanoTime();
    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
    long ms = (System.nanoTime() - t) / 1_000_000;
    var states = new TreeMap<String, String>();
    var m = Pattern.compile("\"name\":\"(\\w+)\",\"status\":\"(\\w+)\"").matcher(response.body());
    while (m.find()) states.put(m.group(1), m.group(2));
    return new Answer(
        response.statusCode(),
        List.copyOf(states.values()),
        List.of("alpha", "beta", "gamma").stream()
            .map(s -> requests.getOrDefault(s + date, new AtomicInteger()).get())
            .toList(),
        ms);
  }

  static int total() {
    return requests.values().stream().mapToInt(AtomicInteger::get).sum();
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

  static HttpServer suppliers(int port) throws IOException {
    var s = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 4096);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    s.createContext("/alpha/", x -> answer(x, "alpha", "{\"offers\":[]}", "application/json"));
    s.createContext("/beta/", x -> answer(x, "beta", "{\"items\":[]}", "application/json"));
    s.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "gamma",
                "<soap:Envelope"
                    + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                    + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>",
                "text/xml;charset=GB18030"));
    s.start();
    return s;
  }

  static void answer(HttpExchange x, String name, String body, String type) throws IOException {
    max.accumulateAndGet(now.incrementAndGet(), Math::max);
    var sent =
        x.getRequestURI()
            + new String(x.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
    var date = Pattern.compile("20\\d\\d-\\d\\d-\\d\\d").matcher(sent);
    int n =
        requests
            .computeIfAbsent(name + (date.find() ? date.group() : "?"), _ -> new AtomicInteger())
            .incrementAndGet();
    int code = status.applyAsInt(n);
    try {
      Thread.sleep(latencyMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    now.decrementAndGet(); // before the answer goes out, or the next request could be counted
    // together with this one
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(code, body.length());
    x.getResponseBody().write(body.getBytes());
    x.close();
  }
}
