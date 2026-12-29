package lab.db;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.management.HotSpotDiagnosticMXBean;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.IMetricsTracker;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One application in a JVM of its own: the same load for every fault, 100 requests per second, each
 * one transaction. Pool 10, connectionTimeout 1 s, leak detection 2 s.
 */
class Load {
  static final int RATE = 100, POOL = 10, TIMEOUT = 1000;

  record Request(double at, double ms, String error) {}

  /** What the pool tells its metrics, before anybody averages it. */
  static class Phase implements IMetricsTracker {
    final String name;
    final double from = now();
    volatile double to = Double.MAX_VALUE;
    final Queue<Long> usage = new ConcurrentLinkedQueue<>(),
        acquire = new ConcurrentLinkedQueue<>(),
        creation = new ConcurrentLinkedQueue<>();
    final AtomicInteger timeouts = new AtomicInteger();

    Phase(String name) {
      this.name = name;
    }
  }

  static final long start = System.nanoTime();
  static final List<Phase> phases = new ArrayList<>();
  static volatile Phase phase = new Phase("warm-up");
  static final Queue<Request> requests = new ConcurrentLinkedQueue<>();
  static final Queue<double[]> samples = new ConcurrentLinkedQueue<>();
  static final Queue<ILoggingEvent> log = new ConcurrentLinkedQueue<>();
  static volatile int rate = RATE;
  static volatile long partnerMs;
  static volatile int leakEvery;
  static int port;
  static String db, variant;
  static HikariDataSource pool;
  static JdbcTemplate jdbc;
  static TransactionTemplate transaction;

  static double now() {
    return (System.nanoTime() - start) / 1e6;
  }

  public static void main(String[] args) throws Exception {
    variant = args[0];
    port = Integer.parseInt(args[1]);
    db = "app_" + variant;
    var logger = (Logger) LoggerFactory.getLogger("com.zaxxer.hikari");
    var appender =
        new AppenderBase<ILoggingEvent>() {
          @Override
          protected void append(ILoggingEvent e) {
            log.add(e);
          }
        };
    appender.setContext(logger.getLoggerContext());
    appender.start();
    logger.addAppender(appender);
    logger.setLevel(Level.INFO);

    pool = pool("shop", POOL);
    jdbc = new JdbcTemplate(pool);
    transaction = new TransactionTemplate(new JdbcTransactionManager(pool));
    Thread.ofPlatform().daemon().start(Load::sample);
    Thread.ofPlatform().daemon().start(Load::arrive);
    Thread.sleep(1200);
    begin("before");
    Thread.sleep(1000);
    if (variant.equals("stop") || variant.equals("kill")) Restart.run();
    else fault();
    phase.to = now();
    System.out.println("R done");
    System.exit(0);
  }

  static HikariDataSource pool(String name, int size) {
    var c = new HikariConfig();
    c.setPoolName(name);
    c.setJdbcUrl("jdbc:mysql://127.0.0.1:" + port + "/" + db + Mysql.OPTIONS);
    c.setUsername("root");
    c.setPassword("lab");
    c.setMaximumPoolSize(size);
    c.setConnectionTimeout(TIMEOUT);
    c.setLeakDetectionThreshold(2000);
    c.setMetricsTrackerFactory((pool, stats) -> new Tracker());
    var ds = new HikariDataSource(c);
    while (ds.getHikariPoolMXBean().getTotalConnections() < size) Proxy.sleep(20);
    return ds;
  }

  static class Tracker implements IMetricsTracker {
    @Override
    public void recordConnectionUsageMillis(long ms) {
      phase.usage.add(ms);
    }

    @Override
    public void recordConnectionAcquiredNanos(long ns) {
      phase.acquire.add(ns / 1_000_000);
    }

    @Override
    public void recordConnectionCreatedMillis(long ms) {
      phase.creation.add(ms);
    }

    @Override
    public void recordConnectionTimeout() {
      phase.timeouts.incrementAndGet();
    }
  }

  // ---- the application

  static void request(int n) {
    if (leakEvery > 0 && n % leakEvery == 0) {
      exportPrices();
      return;
    }
    transaction.executeWithoutResult(s -> {
      int route = ThreadLocalRandom.current().nextInt(200_000);
      jdbc.queryForObject(
          "select max(price) from lab.fare where route = ?", BigDecimal.class, route);
      if (partnerMs > 0) callPartner();
      jdbc.execute("do sleep(0.02)");
      jdbc.update(
          "update seat set sold = sold + 1 where id = ?",
          1 + ThreadLocalRandom.current().nextInt(1000));
    });
  }

  /** The bug: nobody closes this connection. */
  static void exportPrices() {
    try {
      var c = pool.getConnection();
      c.createStatement().executeQuery("select price from lab.fare where id = 1").next();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** A remote call in the middle of a transaction: no SQL, but the connection stays borrowed. */
  static void callPartner() {
    Proxy.sleep(partnerMs);
  }

  // ---- load and observation

  static void arrive() {
    double next = now();
    for (int i = 1; ; i++) {
      while (rate == 0) {
        Proxy.sleep(5);
        next = now();
      }
      int n = i;
      Thread.ofVirtual()
          .name("request-" + n)
          .start(() -> {
            double t = now();
            String error = null;
            try {
              request(n);
            } catch (Throwable e) {
              error = Errors.line(e);
            }
            requests.add(new Request(t, now() - t, error));
          });
      next += 1000.0 / rate;
      long wait = (long) ((next - now()) * 1e6);
      if (wait > 0) LockSupport.parkNanos(wait);
    }
  }

  static void sample() {
    while (pool == null) Proxy.sleep(5);
    var mx = pool.getHikariPoolMXBean();
    while (true) {
      samples.add(
          new double[] {
            now(),
            mx.getActiveConnections(),
            mx.getIdleConnections(),
            mx.getThreadsAwaitingConnection()
          });
      Proxy.sleep(20);
    }
  }

  static void begin(String name) {
    var next = new Phase(name);
    phase.to = next.from;
    phase = next;
    phases.add(next);
  }

  static void fault() throws Exception {
    begin("fault");
    var blocker = inject(true);
    Thread.sleep(2900);
    var evidence = new ArrayList<>(Mysql.processlist(port, db));
    evidence.add("threads: " + threads());
    begin("no traffic");
    rate = 0;
    Thread.sleep(1500); // longer than connectionTimeout, so nobody is in the queue any more
    int left = active();
    evidence.add("active 1.5 s after the traffic stopped, fault still there: " + left);
    evidence.add("   then " + Mysql.processlist(port, db).getFirst());
    rate = normalRate(true);
    begin("fault again");
    Thread.sleep(1000);
    if (blocker != null) blocker.close();
    inject(false);
    begin("fixed");
    double fixed = now();
    Thread.sleep(1700);
    rate = 0;
    begin("end");
    Thread.sleep(800);
    int end = active();
    pool.getHikariPoolMXBean().softEvictConnections();
    Thread.sleep(300);
    report(evidence);
    value("active, traffic off, fault on", left);
    value("active, traffic off, fault gone", end);
    value("active after softEvictConnections()", active());
    recovery(fixed);
  }

  static int normalRate(boolean broken) {
    return broken && variant.equals("traffic") ? 700 : RATE;
  }

  /** Switches the fault on or off. Everything else stays as it is. */
  static AutoCloseable inject(boolean on) throws Exception {
    rate = normalRate(on);
    switch (variant) {
      case "leak" -> leakEvery = on ? 10 : 0;
      case "hold" -> partnerMs = on ? 200 : 0;
      case "slow" -> // the index is still there, the optimizer just may not use it
          Mysql.sql(
              port, "alter table lab.fare alter index route " + (on ? "invisible" : "visible"));
      case "lock" -> {
        if (on) { // another program changes many rows and does not commit
          var c = Mysql.open(port);
          c.setAutoCommit(false);
          c.createStatement().execute("update " + db + ".seat set sold = sold + 1");
          return () -> {
            c.rollback();
            c.close();
          };
        }
      }
      default -> {}
    }
    return null;
  }

  static int active() {
    return pool.getHikariPoolMXBean().getActiveConnections();
  }

  // ---- output

  static void report(List<String> evidence) {
    line("  time    ok/s failed/s  p50 ms  max ms   active  idle  pending(max)");
    double from = phases.getFirst().from;
    for (var p : phases) {
      if (p.name.equals("end")) break;
      double to = Math.min(p.to, now());
      for (double t = p.from; t < to - 100; t += 500) {
        double a = t, b = Math.min(t + 500, to), s = (b - a) / 1000;
        var all = requests.stream().filter(r -> r.at + r.ms >= a && r.at + r.ms < b).toList();
        var ok = all.stream().filter(r -> r.error == null).map(Request::ms).toList();
        var seen = samples.stream().filter(x -> x[0] >= a && x[0] < b).toList();
        line(
            "%5.1f s %6.0f %7.0f %8.0f %7.0f %8s %5s %8.0f   %s",
            (a - from) / 1000,
            ok.size() / s,
            (all.size() - ok.size()) / s,
            quantile(ok, .5),
            quantile(all.stream().map(Request::ms).toList(), 1),
            range(seen, 1),
            range(seen, 2),
            seen.stream().mapToDouble(x -> x[3]).max().orElse(0),
            p.name);
      }
    }
    evidence.forEach(e -> line("%s", e));
    for (var p : phases) {
      if (p.name.equals("end")) continue;
      line(
          "%-11s usage n=%d mean %.0f p50 %.0f max %.0f ms; acquire n=%d mean %.0f max %.0f ms;"
              + " created %d, mean %.0f ms; timeouts %d",
          p.name,
          p.usage.size(),
          mean(p.usage),
          quantile(p.usage, .5),
          quantile(p.usage, 1),
          p.acquire.size(),
          mean(p.acquire),
          quantile(p.acquire, 1),
          p.creation.size(),
          mean(p.creation),
          p.timeouts.get());
      var errors = new TreeMap<String, Integer>();
      for (var r : requests)
        if (r.error != null && r.at + r.ms >= p.from && r.at + r.ms < p.to)
          errors.merge(r.error, 1, Integer::sum);
      errors.forEach((e, n) -> line("   %4d x %s", n, e));
    }
    var logged = new TreeMap<String, Integer>();
    for (var e : log) {
      var m = e.getMessage();
      logged.merge(m.substring(0, Math.min(90, m.length())), 1, Integer::sum);
    }
    logged.forEach((m, n) -> line("pool log %4d x %s", n, m));
    log.stream()
        .filter(e -> e.getMessage().contains("leak detection triggered"))
        .findFirst()
        .ifPresent(e -> {
          line("first leak warning, thread %s, borrowed at:", e.getArgumentArray()[1]);
          for (var frame : e.getThrowableProxy().getStackTraceElementProxyArray())
            if (frame.getStackTraceElement().getClassName().startsWith("lab.")) {
              line("   %s", frame.getStackTraceElement());
              break;
            }
        });
    var fault = phases.get(1);
    double seconds = (fault.to - fault.from) / 1000;
    var good =
        requests.stream()
            .filter(r -> r.error == null && r.at + r.ms >= fault.from && r.at + r.ms < fault.to)
            .count();
    value("ok per second during the fault", Math.round(good / seconds));
    value("usage mean ms before", Math.round(mean(phases.getFirst().usage)));
    value("usage mean ms during the fault", Math.round(mean(fault.usage)));
    value("connections returned during the fault", fault.usage.size());
    value("timeouts during the fault", fault.timeouts.get());
    value("leak warnings", count("leak detection triggered"));
    value("... of them returned later", count("(unleaked)"));
    if (variant.equals("stop") || variant.equals("kill")) return;
    var full =
        samples.stream()
            .filter(x -> x[0] > fault.from && x[2] == 0 && x[1] == POOL)
            .mapToDouble(x -> x[0] - fault.from)
            .findFirst();
    value("ms until the pool is full", full.isPresent() ? Math.round(full.getAsDouble()) : -1);
  }

  static long count(String text) {
    return log.stream().filter(e -> e.getMessage().contains(text)).count();
  }

  /** From the moment the cause is gone to the end of the last failure. */
  static void recovery(double from) {
    double last =
        requests.stream()
            .filter(r -> r.error != null && r.at + r.ms > from)
            .mapToDouble(r -> r.at + r.ms)
            .max()
            .orElse(from);
    long good = requests.stream().filter(r -> r.error == null && r.at > last).count();
    value("ms until the last failure", good == 0 ? "never recovered" : Math.round(last - from));
  }

  static void line(String format, Object... args) {
    System.out.println("T " + format.formatted(args));
  }

  static void value(String name, Object value) {
    System.out.println("V " + name + "|" + value);
  }

  static double mean(Collection<Long> all) {
    return all.stream().mapToLong(x -> x).average().orElse(0);
  }

  static double quantile(Collection<? extends Number> all, double q) {
    var sorted = all.stream().mapToDouble(Number::doubleValue).sorted().toArray();
    return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, sorted.length * q)];
  }

  static String range(List<double[]> seen, int i) {
    var s = seen.stream().mapToDouble(x -> x[i]).summaryStatistics();
    if (s.getCount() == 0) return "-";
    return s.getMin() == s.getMax()
        ? "%.0f".formatted(s.getMin())
        : "%.0f-%.0f".formatted(s.getMin(), s.getMax());
  }

  /** Where the request threads are. The virtual ones are only in the new kind of dump. */
  static Map<String, Integer> threads() throws Exception {
    var dir = Files.createTempDirectory("lab-dump");
    var file = dir.resolve("threads.txt");
    ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
        .dumpThreads(file.toString(), HotSpotDiagnosticMXBean.ThreadDumpFormat.TEXT_PLAIN);
    var found = new ConcurrentHashMap<String, Integer>();
    for (var t : Files.readString(file).split("\n(?=#\\d+ )"))
      if (t.contains("lab.db.Load.request"))
        found.merge(
            t.contains("ConcurrentBag.borrow")
                ? "waits for a connection"
                : t.contains("callPartner")
                    ? "in callPartner"
                    : t.contains("com.mysql.cj") ? "waits for MySQL" : "elsewhere",
            1,
            Integer::sum);
    Files.delete(file);
    Files.delete(dir);
    return new TreeMap<>(found);
  }
}
