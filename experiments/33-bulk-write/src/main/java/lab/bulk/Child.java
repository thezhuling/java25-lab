package lab.bulk;

import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One way of writing in its own JVM: Child name table batch transaction threads rewrite */
public class Child {
  interface Writer {
    void write(List<Fare> batch);
  }

  static HikariDataSource pool;
  static TransactionTemplate tx;
  static JdbcTemplate jdbc;

  public static void main(String[] a) throws Exception {
    String name = a[0], table = a[1];
    int batch = Integer.parseInt(a[2]),
        perTransaction = Integer.parseInt(a[3]),
        threads = Integer.parseInt(a[4]);
    pool =
        Db.pool(threads, Map.of("rewriteBatchedStatements", a[5], "allowLoadLocalInfile", "true"));
    jdbc = new JdbcTemplate(pool);
    tx = new TransactionTemplate(new JdbcTransactionManager(pool));
    var rows = name.equals("saveall") ? Jpa.start(pool).getBean(Jpa.FareRows.class) : null;
    var writer = rows == null ? writer(name, table) : null;

    System.out.println("R ready");
    var all = List.<Fare>of();
    for (String line; (line = IO.readln()) != null; ) {
      var c = line.split(" ");
      if (c[0].equals("roundtrip")) {
        System.out.println("R " + roundTrip());
        continue;
      }
      int n = Integer.parseInt(c[1]), times = Integer.parseInt(c[2]);
      if (all.size() != n) all = Fare.list(n);
      var fares = all;
      Db.sql("truncate table lesson_33." + table);
      var nanos = new long[times];
      var before = Db.sent(pool, threads, false);
      for (int i = 0; i < times; i++) {
        // objects are made outside the measured time
        var entities = new ArrayList<FareRow>();
        if (rows != null) for (var f : fares) entities.add(FareRow.of(f));
        long t0 = System.nanoTime();
        if (rows != null)
          for (int from = 0; from < n; from += batch)
            rows.saveAll(entities.subList(from, Math.min(n, from + batch)));
        else if (name.equals("load"))
          try (var connection = pool.getConnection()) {
            Load.flow(connection, table, fares);
          }
        else if (threads == 1) write(writer, fares, batch, perTransaction);
        else parallel(writer, fares, batch, perTransaction, threads);
        nanos[i] = System.nanoTime() - t0;
      }
      var sent = Db.sent(pool, threads, true).minus(before);
      verify(table, (long) n * times, fares, times);
      Arrays.sort(nanos);
      System.out.println("R " + nanos[times / 2] + " " + sent.commands() + " " + sent.inserts());
      if (name.equals("load") && c[0].equals("warm")) Arrays.fill(Load.steps, 0);
    }
    if (name.equals("load")) System.out.println("R " + Arrays.toString(Load.steps));
    System.exit(0);
  }

  static void write(Writer writer, List<Fare> fares, int batch, int perTransaction) {
    for (int from = 0; from < fares.size(); from += perTransaction) {
      var part = fares.subList(from, Math.min(fares.size(), from + perTransaction));
      tx.executeWithoutResult(_ -> {
        for (int i = 0; i < part.size(); i += batch)
          writer.write(part.subList(i, Math.min(part.size(), i + batch)));
      });
    }
  }

  static void parallel(Writer writer, List<Fare> fares, int batch, int perTransaction, int threads)
      throws Exception {
    int share = fares.size() / threads;
    try (var executor = Executors.newFixedThreadPool(threads)) {
      var running = new ArrayList<Future<?>>();
      for (int i = 0; i < threads; i++) {
        var part = fares.subList(i * share, (i + 1) * share);
        running.add(executor.submit(() -> write(writer, part, batch, perTransaction)));
      }
      for (var f : running) f.get();
    }
  }

  static Writer writer(String name, String table) {
    String sql = Fare.INSERT.formatted(table), named = Fare.INSERT_NAMED.formatted(table);
    var client = JdbcClient.create(jdbc);
    return switch (name) {
      case "row" -> batch -> batch.forEach(f -> jdbc.update(sql, f.values()));
      case "client" ->
          batch -> {
            var spec = client.sql(sql).batch();
            batch.forEach(f -> spec.entry(Arrays.asList(f.values())));
            spec.update();
          };
      case "named" -> batch -> client.sql(named).batch().entries(batch).update();
      default -> batch -> jdbc.batchUpdate(sql, batch.stream().map(Fare::values).toList());
    };
  }

  /** The time of the cheapest command, in nanoseconds: median of 1000 after 500 for warm-up. */
  static long roundTrip() throws Exception {
    var nanos = new long[1000];
    try (var c = pool.getConnection();
        var s = c.createStatement()) {
      for (int i = -500; i < nanos.length; i++) {
        long t0 = System.nanoTime();
        s.execute("do 1");
        if (i >= 0) nanos[i] = System.nanoTime() - t0;
      }
    }
    Arrays.sort(nanos);
    return nanos[nanos.length / 2];
  }

  static void verify(String table, long expected, List<Fare> fares, int times) {
    var sum = fares.stream().map(Fare::price).reduce(java.math.BigDecimal::add).orElseThrow();
    String want = expected + " " + sum.multiply(java.math.BigDecimal.valueOf(times)),
        got = Db.value("select concat(count(*), ' ', sum(price)) from lesson_33." + table);
    if (!want.equals(got)) throw new IllegalStateException("want " + want + ", got " + got);
  }
}
