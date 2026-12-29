package lab.pool;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 27-hikaricp
/// ```
///
/// Starts modern on a random port with its own database lesson_27, in which reading a quote takes
/// 40 ms.
class ModernCheck {
  static final int RATE = 300,
      SECONDS = 8,
      INSTANCES = 4,
      EXTRA = 1,
      MAX_CONNECTIONS = 151,
      OTHERS = 21,
      WAIT_TIMEOUT_S = 600,
      CALLER_MS = 3000;
  static final HttpClient http =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  static int failed, port;

  static int run(Path jar) throws Exception {
    tables();
    var log = Files.createTempFile("modern", ".log");
    var modern =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=0",
                "--spring.datasource.url=" + Db.MYSQL + "lesson_27" + Db.OPTIONS,
                "--management.endpoints.web.exposure.include=metrics,env",
                "--management.endpoint.env.show-values=always")
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    var hook = new Thread(modern::destroyForcibly);
    Runtime.getRuntime().addShutdownHook(hook);
    boolean finished = false;
    try {
      port = port(modern, log);
      load(50, 2); // warm up
      double uses = metric("usage", "COUNT"), held = metric("usage", "TOTAL_TIME");
      load(50, 3);
      System.out.printf(
          "        at 50 per second a connection is held %.1f ms%n",
          1000 * (metric("usage", "TOTAL_TIME") - held) / (metric("usage", "COUNT") - uses));
      uses = metric("usage", "COUNT");
      held = metric("usage", "TOTAL_TIME");
      double count = metric("acquire", "COUNT"),
          waited = metric("acquire", "TOTAL_TIME"),
          timeouts = metric("timeout", "COUNT");
      int errors = load(RATE, SECONDS);
      count = metric("acquire", "COUNT") - count;
      waited = 1000 * (metric("acquire", "TOTAL_TIME") - waited) / count;
      held = 1000 * (metric("usage", "TOTAL_TIME") - held) / (metric("usage", "COUNT") - uses);
      timeouts = metric("timeout", "COUNT") - timeouts;
      int size = (int) metric("max", "VALUE"),
          limit = (MAX_CONNECTIONS - OTHERS) / (INSTANCES + EXTRA);
      System.out.printf(
          "        pool %d; %d GET /quotes/1 per second for %d s; %.0f connections borrowed, each"
              + " held %.1f ms, mean wait %.1f ms%n",
          size, RATE, SECONDS, count, held, waited);
      System.out.printf(
          "        Little: %.0f per second x %.4f s = %.1f busy, %.0f%% of the pool%n",
          count / SECONDS,
          held / 1000,
          count / SECONDS * held / 1000,
          100 * count / SECONDS * held / 1000 / size);
      check(errors == 0, "every request got a 200", errors + " did not");
      check(timeouts == 0, "nobody gave up waiting for a connection", timeouts + " timeouts");
      check(waited < 20, "mean wait for a connection below 20 ms", "%.1f ms".formatted(waited));
      double busy = count / SECONDS * held / 1000 / size;
      check(
          busy <= .85,
          "at most 85% of the pool is busy on average, the rest is for the peaks",
          "%.0f%%".formatted(100 * busy));
      check(
          size <= limit,
          "(%d instances + %d while deploying) x pool <= %d - %d, so at most %d"
              .formatted(INSTANCES, EXTRA, MAX_CONNECTIONS, OTHERS, limit),
          size);
      long timeout = setting("connection-timeout"), lifetime = setting("max-lifetime");
      check(
          timeout >= 250 && timeout < CALLER_MS,
          "connection-timeout is set, below the " + CALLER_MS + " ms the caller waits",
          timeout < 0 ? "nothing" : timeout);
      check(
          lifetime >= 30_000 && lifetime < WAIT_TIMEOUT_S * 1000L,
          "max-lifetime is set, below the wait_timeout of " + WAIT_TIMEOUT_S + " s",
          lifetime < 0 ? "nothing" : lifetime);
      finished = true;
    } catch (Exception e) {
      System.out.println("FAILED  " + e);
    } finally {
      modern.destroyForcibly().waitFor();
      Files.delete(log);
    }
    boolean passed = finished && failed == 0;
    System.out.println(
        passed
            ? "EXERCISE PASSED"
            : "EXERCISE FAILED, " + failed + " checks" + (finished ? "" : ", stopped early"));
    return passed ? 0 : 1;
  }

  /**
   * Requests at random moments, not waiting for the earlier ones. Returns how many did not get a
   * 200.
   */
  static int load(int rate, int seconds) {
    var bad = new AtomicInteger();
    var random = new Random(27);
    long next = System.nanoTime(), end = next + TimeUnit.SECONDS.toNanos(seconds);
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      while ((next += (long) (-Math.log(1 - random.nextDouble()) / rate * 1e9)) < end) {
        for (long left; (left = next - System.nanoTime()) > 0; ) LockSupport.parkNanos(left);
        threads.submit(() -> {
          try {
            if (get("/quotes/1").statusCode() != 200) bad.incrementAndGet();
          } catch (Exception e) {
            bad.incrementAndGet();
          }
        });
      }
    }
    return bad.get();
  }

  static HttpResponse<String> get(String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  static double metric(String name, String statistic) throws Exception {
    var answer = get("/actuator/metrics/hikaricp.connections." + name);
    var m =
        Pattern.compile("\"statistic\":\"" + statistic + "\",\"value\":([-0-9.E]+)")
            .matcher(answer.body());
    if (!m.find())
      throw new IllegalStateException(
          "no metric hikaricp.connections."
              + name
              + ": "
              + answer.statusCode()
              + " "
              + answer.body());
    return Double.parseDouble(m.group(1));
  }

  /** -1 when the property is not there or not a plain number of milliseconds. */
  static long setting(String name) throws Exception {
    var m =
        Pattern.compile("\"property\":\\{[^}]*\"value\":\"?(\\d+)\"?[,}]")
            .matcher(get("/actuator/env/spring.datasource.hikari." + name).body());
    return m.find() ? Long.parseLong(m.group(1)) : -1;
  }

  static void tables() throws Exception {
    Db.sql(
        "drop database if exists lesson_27",
        "create database lesson_27 character set utf8mb4",
        "create table lesson_27.quote_data (id bigint not null auto_increment primary key, origin"
            + " char(3) not null, destination char(3) not null, depart_date date not null, adults"
            + " int not null, created_at datetime(3) not null default current_timestamp(3))",
        "create table lesson_27.quote_offer (id bigint not null auto_increment primary key,"
            + " quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not"
            + " null, carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2)"
            + " not null, currency char(3) not null, baggage varchar(32) null, depart_at datetime"
            + " not null, valid_until datetime not null, key idx_quote (quote_id))",
        "insert into lesson_27.quote_data (id, origin, destination, depart_date, adults) values (1,"
            + " 'HKG', 'TPE', '2027-03-01', 2)",
        "insert into lesson_27.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, depart_at, valid_until) values (1, 'alpha', 'CX564', 'Cathay', 'Y',"
            + " 894.30, 'HKD', '2027-03-01 08:00:00', '2027-03-01 00:00:00')",
        "create view lesson_27.quote as select * from lesson_27.quote_data where sleep(0.04) = 0");
  }

  static int port(Process modern, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return Integer.parseInt(m.group(1));
      if (!modern.isAlive()) break;
      Thread.sleep(200);
    }
    List<String> lines = Files.readAllLines(log);
    throw new IllegalStateException(
        "modern did not start\n"
            + String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size())));
  }

  static void check(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "ok      " : "FAILED  ") + what + (ok ? "" : ", saw " + seen));
  }
}
