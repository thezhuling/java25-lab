package lab.pool;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** One variant, one JVM. Prints lines that start with "R " for the parent. */
public class Child {
  /** One request: milliseconds until it had a connection, milliseconds it kept it. */
  record Request(double waited, double held, boolean ok, String error) {}

  public static void main(String[] args) throws Exception {
    int size = Integer.parseInt(args[1]);
    switch (args[0]) {
      case "burst" -> burst(size, args[2], Integer.parseInt(args[3]), Integer.parseInt(args[4]));
      case "steady" ->
          steady(
              size, Integer.parseInt(args[2]), Integer.parseInt(args[3]), Long.parseLong(args[4]));
      case "gauge" -> gauge(size);
      default -> throw new IllegalArgumentException(args[0]);
    }
  }

  static HikariConfig config(int size, String options) {
    var config = new HikariConfig();
    config.setPoolName("lab");
    config.setJdbcUrl(Db.MYSQL + "lesson_27" + Db.OPTIONS + options);
    config.setUsername("root");
    config.setPassword("lab");
    config.setMaximumPoolSize(size);
    return config;
  }

  /** The pool opens its connections one after another, so wait until all are there. */
  static HikariDataSource filled(HikariConfig config) throws Exception {
    var pool = new HikariDataSource(config);
    while (pool.getHikariPoolMXBean().getTotalConnections() < config.getMaximumPoolSize())
      Thread.sleep(20);
    return pool;
  }

  static Request request(HikariDataSource pool, String sql) {
    long t0 = System.nanoTime(), t1 = 0;
    try (var c = pool.getConnection()) {
      t1 = System.nanoTime();
      try (var s = c.createStatement();
          var r = s.executeQuery(sql)) {
        while (r.next()) {}
      }
    } catch (SQLException e) {
      double waited = (System.nanoTime() - t0) / 1e6;
      return new Request(
          waited,
          0,
          false,
          (e instanceof SQLTransientConnectionException ? "timeout: " : "OTHER: ")
              + e.getMessage());
    }
    return new Request((t1 - t0) / 1e6, (System.nanoTime() - t1) / 1e6, true, null);
  }

  /**
   * All requests at the same moment, each in its own virtual thread. Returns the milliseconds until
   * the last one is done.
   */
  static double batch(
      HikariDataSource pool, String sql, int requests, ConcurrentLinkedQueue<Request> done)
      throws Exception {
    var start = new CountDownLatch(1);
    long t0;
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < requests; i++)
        threads.submit(() -> {
          start.await();
          return done.add(request(pool, sql));
        });
      Thread.sleep(50);
      t0 = System.nanoTime();
      start.countDown();
    }
    return (System.nanoTime() - t0) / 1e6;
  }

  static void burst(int size, String kind, int requests, int shots) throws Exception {
    var sql = kind.equals("waiting") ? Db.WAITING : Db.COMPUTING;
    try (var pool = filled(config(size, ""))) {
      batch(pool, sql, kind.equals("waiting") ? 100 : 300, new ConcurrentLinkedQueue<>());
      for (int i = 0; i < shots; i++) {
        var done = new ConcurrentLinkedQueue<Request>();
        double elapsed = batch(pool, sql, requests, done);
        print(
            elapsed,
            mean(done.stream().map(Request::waited).toList()),
            mean(done.stream().map(Request::held).toList()),
            done.stream().filter(r -> !r.ok).count());
      }
    }
  }

  /**
   * Requests arrive at random moments, on average "rate" per second, whether the earlier ones are
   * done or not.
   */
  static void steady(int size, int rate, int seconds, long seed) throws Exception {
    var config = config(size, "");
    config.setConnectionTimeout(1000);
    try (var pool = filled(config)) {
      batch(pool, Db.WAITING, 100, new ConcurrentLinkedQueue<>());
      var registry = new SimpleMeterRegistry();
      pool.setMetricRegistry(registry);
      HikariPoolMXBean bean = pool.getHikariPoolMXBean();
      List<Integer> active = new ArrayList<>(), pending = new ArrayList<>();
      var done = new ConcurrentLinkedQueue<Request>();
      var random = new Random(seed);
      long t0 = System.nanoTime(), end = t0 + TimeUnit.SECONDS.toNanos(seconds), next = t0;
      var sampler =
          Thread.ofPlatform()
              .start(() -> {
                while (System.nanoTime() < end) {
                  active.add(bean.getActiveConnections());
                  pending.add(bean.getThreadsAwaitingConnection());
                  LockSupport.parkNanos(5_000_000);
                }
              });
      try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
        while ((next += (long) (-Math.log(1 - random.nextDouble()) / rate * 1e9)) < end) {
          for (long left; (left = next - System.nanoTime()) > 0; ) LockSupport.parkNanos(left);
          threads.submit(() -> done.add(request(pool, Db.WAITING)));
        }
      }
      sampler.join();
      var ok = done.stream().filter(Request::ok).toList();
      var waited = ok.stream().map(Request::waited).sorted().toList();
      var acquire = registry.get("hikaricp.connections.acquire").timer();
      print(
          done.size(),
          done.size() - ok.size(),
          active.stream().mapToInt(i -> i).average().orElse(0),
          active.stream().mapToInt(i -> i).max().orElse(0),
          pending.stream().mapToInt(i -> i).average().orElse(0),
          pending.stream().mapToInt(i -> i).max().orElse(0),
          mean(waited),
          waited.get((int) Math.ceil(waited.size() * .99) - 1),
          waited.getLast(),
          mean(ok.stream().map(Request::held).toList()),
          registry.get("hikaricp.connections.timeout").counter().count(),
          acquire.count(),
          acquire.max(TimeUnit.MILLISECONDS),
          registry.get("hikaricp.connections.usage").timer().mean(TimeUnit.MILLISECONDS));
      done.stream()
          .filter(r -> !r.ok)
          .map(Request::error)
          .filter(e -> e.startsWith("OTHER"))
          .limit(1)
          .forEach(e -> System.out.println("M " + e));
      done.stream()
          .filter(r -> !r.ok)
          .map(Request::error)
          .limit(1)
          .forEach(e -> System.out.println("M " + e));
    }
  }

  /** P7: a queue of about 300 ms, seen by the gauge and by the MXBean. */
  static void gauge(int size) throws Exception {
    var config = config(size, "");
    var registry = new SimpleMeterRegistry();
    config.setMetricRegistry(registry);
    try (var pool = filled(config)) {
      batch(pool, Db.WAITING, size, new ConcurrentLinkedQueue<>());
      for (int delay : new int[] {0, 1100}) {
        Thread.sleep(1100);
        var gauge = registry.get("hikaricp.connections.pending").gauge();
        gauge.value(); // like a scrape that came just before the queue
        int seenByGauge = 0, seenByBean = 0, reads = 0;
        if (delay > 0) Thread.sleep(delay);
        var peak =
            Thread.ofPlatform()
                .start(() -> {
                  try {
                    batch(pool, Db.WAITING, 7 * size, new ConcurrentLinkedQueue<>());
                  } catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                });
        if (delay > 0) Thread.sleep(150); // the first read falls into the queue
        while (peak.isAlive()) {
          seenByGauge = Math.max(seenByGauge, (int) gauge.value());
          seenByBean =
              Math.max(seenByBean, pool.getHikariPoolMXBean().getThreadsAwaitingConnection());
          reads++;
          Thread.sleep(10);
        }
        System.out.printf(
            "P7 last read %-24s gauge pending shows at most %2d, MXBean at most %2d, in %d reads"
                + " each%n",
            delay == 0 ? "just before the queue:" : "over 1 s before:",
            seenByGauge,
            seenByBean,
            reads);
      }
      var acquire = registry.get("hikaricp.connections.acquire").timer();
      System.out.printf(
          "P7 timer hikaricp.connections.acquire: count %d, max %.0f ms%n",
          acquire.count(), acquire.max(TimeUnit.MILLISECONDS));
    }
  }

  static double mean(List<Double> values) {
    return values.stream().mapToDouble(d -> d).average().orElse(0);
  }

  static void print(Number... values) {
    var line = new StringBuilder("R");
    for (var v : values) line.append(' ').append("%.2f".formatted(v.doubleValue()));
    System.out.println(line);
  }
}
