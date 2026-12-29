package lab.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One application in a JVM of its own, with exactly one timeout (the last one has two), in every
 * situation at the same time. The timeouts are properties, none is in the URL. Only "network
 * silent" sets two of them in the code, its pool is not the one of Boot.
 */
@SpringBootApplication
public class Timeouts {
  static final int WATCH_MS = 6500;
  static final Map<String, List<String>> LAYERS = new LinkedHashMap<>();

  static {
    var driver = "--spring.datasource.hikari.data-source-properties.";
    LAYERS.put("none", List.of());
    LAYERS.put(
        "connection-timeout 2 s", List.of("--spring.datasource.hikari.connection-timeout=2000"));
    LAYERS.put("transaction timeout 2 s", List.of("--spring.transaction.default-timeout=2s"));
    LAYERS.put(
        "JPA query timeout 2 s",
        List.of("--spring.jpa.properties.jakarta.persistence.query.timeout=2000"));
    LAYERS.put("socketTimeout 3 s", List.of(driver + "socketTimeout=3000"));
    LAYERS.put(
        "max_execution_time 2 s", List.of(driver + "sessionVariables=max_execution_time=2000"));
    LAYERS.put(
        "innodb_lock_wait_timeout 2 s",
        List.of(driver + "sessionVariables=innodb_lock_wait_timeout=2"));
    // not in the predictions: how two of them add up
    LAYERS.put(
        "transaction timeout 2 s and socketTimeout 3 s",
        List.of("--spring.transaction.default-timeout=2s", driver + "socketTimeout=3000"));
  }

  static final List<String> SITUATIONS =
      List.of(
          "pool empty",
          "slow SELECT",
          "slow SELECT, only CPU",
          "slow em.find",
          "UPDATE waits for a lock",
          "Java sleeps 3 s, then SQL",
          "Java sleeps 3 s, no more SQL",
          "network silent");

  /** A view, reading a row of it takes 50 s. */
  @Entity(name = "slow_fare")
  static class SlowFare {
    @Id Integer id;
    Integer price;
  }

  interface Work {
    void run() throws Exception;
  }

  record Outcome(double ms, String error, String server) {}

  static final Map<String, Outcome> outcomes = new LinkedHashMap<>();

  public static void main(String[] args) throws Exception {
    int port = Integer.parseInt(args[0]);
    int number = Integer.parseInt(args[1]);
    var layer = List.copyOf(LAYERS.keySet()).get(number);
    String db = "limit_" + number;
    var proxy = new Proxy(port);
    var options =
        new ArrayList<>(
            List.of(
                "--spring.main.banner-mode=off",
                "--spring.main.web-application-type=none",
                "--logging.level.root=off",
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:"
                    + proxy.port()
                    + "/"
                    + db
                    + Mysql.OPTIONS,
                "--spring.datasource.username=root",
                "--spring.datasource.password=lab"));
    options.addAll(LAYERS.get(layer));
    var context = SpringApplication.run(Timeouts.class, options.toArray(String[]::new));
    var pool = context.getBean(HikariDataSource.class);
    while (pool.getHikariPoolMXBean().getTotalConnections() < pool.getMaximumPoolSize())
      Proxy.sleep(20);
    situations(context, pool, port, db, layer, proxy);
    Thread.sleep(WATCH_MS);
    for (var s : SITUATIONS) {
      Outcome o;
      synchronized (outcomes) {
        o = outcomes.get(s);
      }
      System.out.println(
          "V "
              + s
              + "|"
              + (o == null
                  ? "still waiting after %.1f s".formatted(WATCH_MS / 1000.0)
                  : "%.1f s %s%s".formatted(o.ms / 1000, o.error, o.server)));
    }
    System.out.println("R done");
    Runtime.getRuntime().halt(0); // connections with a stuck reader would delay a normal exit
  }

  static void situations(
      ConfigurableApplicationContext context,
      HikariDataSource pool,
      int port,
      String db,
      String layer,
      Proxy proxy)
      throws Exception {
    var em = context.getBean(EntityManager.class);
    var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    // The defaults of Boot, spring.transaction.default-timeout included, are in the manager.

    var small = copy(pool);
    var taken = small.getConnection();
    watch("pool empty", port, db, null, () -> small.getConnection().close());

    watch(
        "slow SELECT",
        port,
        db,
        "tiny",
        () ->
            transaction.execute(s ->
                em.createNativeQuery("select count(*) from tiny where sleep(0.01) = 0")
                    .getSingleResult()));
    watch(
        "slow SELECT, only CPU",
        port,
        db,
        "lab.fare",
        () ->
            transaction.execute(s ->
                em.createNativeQuery(
                        "select count(*) from lab.fare a join lab.fare b on a.price + b.price < 0")
                    .getSingleResult()));
    watch(
        "slow em.find",
        port,
        db,
        "slow_fare",
        () -> transaction.execute(s -> em.find(SlowFare.class, 1)));

    var other = Mysql.open(port);
    other.setAutoCommit(false);
    other.createStatement().execute("update " + db + ".seat set sold = 0 where id = 1");
    watch(
        "UPDATE waits for a lock",
        port,
        db,
        "seat",
        () ->
            transaction.execute(s ->
                em.createNativeQuery("update seat set sold = 1 where id = 1").executeUpdate()));

    for (boolean more : new boolean[] {true, false})
      watch(
          more ? "Java sleeps 3 s, then SQL" : "Java sleeps 3 s, no more SQL",
          port,
          db,
          null,
          () ->
              transaction.execute(s -> {
                em.createNativeQuery("select 1").getSingleResult();
                Proxy.sleep(3000);
                return more ? em.createNativeQuery("select 2").getSingleResult() : null;
              }));

    // A second pool with the same settings behind a proxy of its own, so that only this one is cut
    // off. JdbcTemplate reaches the driver by the same Statement.setQueryTimeout as JPA.
    var silent = new Proxy(port);
    var behind = copy(pool, pool.getJdbcUrl().replace(":" + proxy.port(), ":" + silent.port()));
    var jdbc = new JdbcTemplate(behind);
    if (layer.startsWith("JPA query")) jdbc.setQueryTimeout(2);
    var plain = new TransactionTemplate(new JdbcTransactionManager(behind));
    if (layer.startsWith("transaction")) plain.setTimeout(2);
    watch(
        "network silent",
        port,
        db,
        null,
        () ->
            plain.execute(s -> {
              jdbc.queryForObject("select 1", Integer.class);
              silent.silent = true;
              return jdbc.queryForObject("select 2", Integer.class);
            }));
    keep = List.of(taken, other, small, behind);
  }

  static Object keep;

  static HikariDataSource copy(HikariDataSource pool) {
    return copy(pool, pool.getJdbcUrl());
  }

  static HikariDataSource copy(HikariDataSource pool, String url) {
    var c = new HikariConfig();
    pool.copyStateTo(c);
    c.setPoolName(null);
    c.setMetricRegistry(null);
    c.setJdbcUrl(url);
    c.setMaximumPoolSize(1);
    return new HikariDataSource(c);
  }

  /** Runs it on a thread of its own and, 1 s after it came back, asks MySQL if the SQL is gone. */
  static void watch(String situation, int port, String db, String text, Work work) {
    Thread.ofVirtual()
        .start(() -> {
          long t = System.nanoTime();
          String error = "ok";
          try {
            work.run();
          } catch (Throwable e) {
            error = Errors.line(e);
          }
          double ms = (System.nanoTime() - t) / 1e6;
          String server = "";
          if (text != null && ms < WATCH_MS - 1200) {
            Proxy.sleep(1000);
            try {
              var n =
                  Mysql.value(
                      port,
                      "select count(*) from performance_schema.processlist where db = '"
                          + db
                          + "' and command <> 'Sleep' and info like '%"
                          + text
                          + "%'");
              server = n.equals("0") ? "; SQL gone" : "; SQL STILL RUNS in MySQL";
            } catch (Exception e) {
              server = "; " + e;
            }
          }
          synchronized (outcomes) {
            outcomes.put(situation, new Outcome(ms, error, server));
          }
        });
  }
}
