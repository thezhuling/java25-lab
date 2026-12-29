package lab.bulk;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Lesson 33: bulk writes. Needs the MySQL of bin/up; creates the database lesson_33 and drops it,
/// and switches local_infile on for as long as it runs. Measure with:
///
/// ```
/// bin/lock bin/lesson 33-bulk-write
/// ```
///
/// - LAB_SMALL=1 only checks that the program works.
/// - LAB_CHECK=modern/target/modern.jar checks the exercise instead.
public class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final int ROUNDS = SMALL ? 1 : 4,
      SLOW = SMALL ? 1000 : 5000,
      FAST = SMALL ? 20_000 : 100_000;

  record Variant(
      String key,
      String label,
      String writer,
      int batch,
      int perTransaction,
      int threads,
      boolean rewrite,
      int rows) {}

  static final List<Variant> VARIANTS =
      List.of(
          new Variant("row", "one INSERT per row", "row", 1000, 1000, 1, true, SLOW),
          new Variant(
              "saveall", "JPA saveAll, batch_size=1000", "saveall", 1000, 1000, 1, true, SLOW),
          new Variant(
              "off", "JdbcTemplate batch, rewrite off", "template", 1000, 1000, 1, false, SLOW),
          new Variant(
              "on", "JdbcTemplate batch, rewrite on", "template", 1000, 1000, 1, true, FAST),
          new Variant(
              "client", "JdbcClient batch, ? parameters", "client", 1000, 1000, 1, true, FAST),
          new Variant(
              "named", "JdbcClient batch, entries(list)", "named", 1000, 1000, 1, true, FAST),
          new Variant(
              "b100", "batch 100, commit per 10000", "template", 100, 10_000, 1, true, FAST),
          new Variant(
              "b1000", "batch 1000, commit per 10000", "template", 1000, 10_000, 1, true, FAST),
          new Variant(
              "b10000", "batch 10000, commit per 10000", "template", 10_000, 10_000, 1, true, FAST),
          new Variant(
              "index", "rewrite on, two more indexes", "template", 1000, 1000, 1, true, FAST),
          new Variant("four", "rewrite on, 4 threads", "template", 1000, 1000, 4, true, FAST),
          new Variant("load", "LOAD DATA, check, merge", "load", 0, 0, 1, true, FAST));

  static final Map<String, List<Double>> speed = new LinkedHashMap<>(); // rows per second
  static final Map<String, double[]> sent = new LinkedHashMap<>(); // per 1000 rows

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    var check = System.getenv("LAB_CHECK");
    var hook = new Thread(Db::cleanUp);
    Runtime.getRuntime().addShutdownHook(hook);
    int status = 0;
    try {
      Db.create();
      if (check != null && !check.isBlank())
        status = ExerciseCheck.run(Path.of(check).toAbsolutePath());
      else {
        if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
        System.out.println(
            Db.value(
                "select concat('MySQL ', version(), ', flush_log_at_trx_commit=',"
                    + " @@innodb_flush_log_at_trx_commit, ', log_bin=', @@log_bin, ',"
                    + " max_allowed_packet=', @@max_allowed_packet, ', local_infile=',"
                    + " @@local_infile)"));
        load("before");
        Db.allowLocalInfile();
        measure();
        report();
        Probes.client();
        BadData.run();
        Db.restoreLocalInfile();
        Assigned.run();
        load("after");
        System.out.printf(
            "local_infile is back to %s, total %d s%n",
            Db.value("select @@global.local_infile"), (System.nanoTime() - t0) / 1_000_000_000);
      }
    } finally {
      Db.cleanUp();
      Runtime.getRuntime().removeShutdownHook(hook);
    }
    System.exit(status);
  }

  static void measure() throws Exception {
    var children = new LinkedHashMap<String, Proc>();
    for (var v : VARIANTS) {
      Db.sql(
          Db.TABLE.formatted(
              "fare_" + v.key,
              v.key.equals("index")
                  ? ", key idx_route (origin, destination, depart_at), key idx_flight (flight_no)"
                  : ""));
      children.put(
          v.key,
          new Proc(
              List.of(
                  "-Xms512m",
                  "-Xmx512m",
                  "-cp",
                  System.getProperty("java.class.path"),
                  "-Dloader.main=lab.bulk.Child",
                  "org.springframework.boot.loader.launch.PropertiesLauncher",
                  v.writer,
                  "fare_" + v.key,
                  "" + v.batch,
                  "" + v.perTransaction,
                  "" + v.threads,
                  "" + v.rewrite)));
    }
    for (var v : VARIANTS)
      children.get(v.key).ask("warm " + (v.rows == FAST ? FAST : SLOW / 2) + " 1");
    var roundTrips = new ArrayList<Double>();
    for (int round = 0; round < ROUNDS; round++) {
      roundTrips.add(Long.parseLong(children.get("off").ask("roundtrip")) / 1e3);
      var order = new ArrayList<>(VARIANTS);
      Collections.rotate(order, -5 * round);
      if (round % 2 == 1) Collections.reverse(order);
      for (var v : order) {
        var answer = children.get(v.key).ask("run " + v.rows + " 1").split(" ");
        speed
            .computeIfAbsent(v.key, _ -> new ArrayList<>())
            .add(v.rows / (Long.parseLong(answer[0]) / 1e9));
        sent.put(
            v.key,
            new double[] {
              Long.parseLong(answer[1]) * 1000.0 / v.rows,
              Long.parseLong(answer[2]) * 1000.0 / v.rows
            });
      }
    }
    roundTripMicros = median(roundTrips);
    System.out.printf(
        "%nround trip of the cheapest command (do 1): %.0f us, rounds %s%n",
        roundTripMicros, list(roundTrips, "%.0f"));
    // few rows: from how many on does the batch pay?
    var few = new LinkedHashMap<String, List<Double>>();
    for (int round = 0; round < (SMALL ? 1 : 3); round++)
      for (var size : List.of("10 40", "100 10", "1000 3"))
        for (var key : round % 2 == 0 ? List.of("saveall", "on") : List.of("on", "saveall"))
          few.computeIfAbsent(size.split(" ")[0] + " " + key, _ -> new ArrayList<>())
              .add(Long.parseLong(children.get(key).ask("few " + size).split(" ")[0]) / 1e6);
    for (int n : new int[] {10, 100, 1000}) {
      var jpa = few.get(n + " saveall");
      var batch = few.get(n + " on");
      System.out.printf(
          "P4  write %4d rows once: saveAll %s ms, JdbcTemplate batch %s ms%s%n",
          n, list(jpa, "%.1f"), list(batch, "%.1f"), compare(jpa, batch));
    }
    System.out.println();
    for (var v : VARIANTS) if (!v.key.equals("load")) children.get(v.key).close();
    var steps = children.get("load").finish().replaceAll("[\\[\\] ]", "").split(",");
    var ms = Arrays.stream(steps).mapToDouble(s -> Long.parseLong(s) / 1e6 / ROUNDS).toArray();
    double total = Arrays.stream(ms).sum();
    loadSteps =
        "load %.0f ms, check %.0f ms, merge %.0f ms (%.0f%% of the flow), create and drop %.0f ms, make the text %.0f ms; mean of the rounds"
            .formatted(ms[0], ms[1], ms[2], 100 * ms[2] / total, ms[3], ms[4]);
  }

  static double roundTripMicros;
  static String loadSteps;

  static void report() {
    System.out.printf(
        "P1  %-34s %7s %6s %9s %8s   P2, P3, P4, P5, P6  rows per second%n",
        "", "rows", "tx of", "commands", "INSERTs");
    System.out.printf("    %-34s %7s %6s %9s %8s%n", "", "", "", "/1000 rows", "/1000");
    for (var v : VARIANTS) {
      var s = sorted(speed.get(v.key));
      System.out.printf(
          "    %-34s %7d %6s %9.2f %8.2f   median %,8.0f [%,.0f to %,.0f]  rounds %s%n",
          v.label,
          v.rows,
          v.perTransaction == 0 ? "all" : v.perTransaction,
          sent.get(v.key)[0],
          sent.get(v.key)[1],
          median(s),
          s.getFirst(),
          s.getLast(),
          list(speed.get(v.key), "%.0f"));
    }
    System.out.println();
    double off = 1e6 / median(speed.get("off")), on = 1e6 / median(speed.get("on"));
    double fewer = sent.get("off")[0] - sent.get("on")[0];
    System.out.printf(
        "P2  1000 rows take %.0f ms with rewrite off and %.0f ms with rewrite on, %.0f ms less%n",
        off, on, off - on);
    System.out.printf(
        "    %.0f commands less x %.0f us = %.0f ms, that is %.0f%% of it%n",
        fewer,
        roundTripMicros,
        fewer * roundTripMicros / 1000,
        100 * fewer * roundTripMicros / 1000 / (off - on));
    pair("P2", "on", "off");
    pair("P2", "row", "off");
    pair("P2", "row", "saveall");
    pair("P3", "client", "on");
    pair("P3", "named", "on");
    pair("P4", "b1000", "b100");
    pair("P4", "b1000", "b10000");
    pair("P4", "b1000", "on");
    pair("P5", "load", "on");
    pair("P5", "load", "four");
    pair("P5", "four", "on");
    System.out.println("P5  " + loadSteps);
    pair("P6", "on", "index");
  }

  static void pair(String prediction, String a, String b) {
    System.out.printf(
        "%s  %s / %s%s%n", prediction, label(a), label(b), compare(speed.get(a), speed.get(b)));
  }

  static String label(String key) {
    return VARIANTS.stream().filter(v -> v.key.equals(key)).findFirst().orElseThrow().label;
  }

  static String compare(List<Double> a, List<Double> b) {
    var x = sorted(a);
    var y = sorted(b);
    if (a.size() < 2) return ": one round only, no conclusion";
    boolean overlap = x.getFirst() <= y.getLast() && y.getFirst() <= x.getLast();
    return overlap
        ? ": no difference, the ranges overlap"
        : ": %.2f times (medians)".formatted(median(x) / median(y));
  }

  static List<Double> sorted(List<Double> values) {
    return values.stream().sorted().toList();
  }

  static double median(List<Double> values) {
    var s = sorted(values);
    int n = s.size();
    return (s.get((n - 1) / 2) + s.get(n / 2)) / 2;
  }

  static String list(List<Double> values, String format) {
    return values.stream().map(format::formatted).toList().toString();
  }

  static void load(String when) throws Exception {
    var uptime = new ProcessBuilder("uptime").redirectErrorStream(true).start();
    System.out.println(
        "machine "
            + when
            + ": "
            + new String(uptime.getInputStream().readAllBytes())
                .trim()
                .replaceAll(".*load", "load"));
  }
}
