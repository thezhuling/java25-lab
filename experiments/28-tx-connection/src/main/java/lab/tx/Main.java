package lab.tx;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

/**
 * Lesson 28: how long does a transaction keep its connection? Needs the MySQL of bin/up; creates
 * the database lesson_28 and drops it. Measure with bin/lock bin/lesson 28-tx-connection.
 * LAB_SMALL=1 only checks that the program works. LAB_CHECK=modern/target/modern.jar checks the
 * exercise instead.
 */
public class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final int ROUNDS = SMALL ? 1 : 3, REQUESTS = SMALL ? 60 : 300, POOL = 10, REMOTE_MS = 200;
  static final String EAGER = "--spring.datasource.connection-fetch=eager",
      LAZY = "--spring.datasource.connection-fetch=lazy",
      SIZE = "--spring.datasource.hikari.maximum-pool-size=";

  record Variant(String manager, String order, String fetch) {
    @Override
    public String toString() {
      return "%-4s %-29s %-5s"
          .formatted(
              manager,
              switch (order) {
                case "remote-sql" -> "tx { remote, SQL }";
                case "sql-remote" -> "tx { SQL, remote }";
                default -> "remote, then tx { SQL }";
              },
              fetch);
    }
  }

  static final Variant A = new Variant("jpa", "remote-sql", "eager"),
      B = new Variant("jpa", "remote-sql", "lazy"),
      C = new Variant("jdbc", "remote-sql", "eager"),
      D = new Variant("jdbc", "remote-sql", "lazy"),
      E = new Variant("jpa", "sql-remote", "eager"),
      F = new Variant("jpa", "sql-remote", "lazy"),
      G = new Variant("jpa", "outside", "eager");

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    var check = System.getenv("LAB_CHECK");
    var hook = new Thread(Db::drop);
    Runtime.getRuntime().addShutdownHook(hook);
    int status = 0;
    try {
      if (check != null && !check.isBlank())
        status = ExerciseCheck.run(Path.of(check).toAbsolutePath());
      else {
        if (SMALL) System.out.println("LAB_SMALL: functional check, the numbers mean nothing");
        load("before");
        Db.create();
        measured(alone());
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
          probes(threads);
        }
        load("after");
        System.out.printf("total %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
      }
    } finally {
      Db.drop();
      Runtime.getRuntime().removeShutdownHook(hook);
    }
    System.exit(status);
  }

  /**
   * One request at a time: how long is the connection held? Returns the mean for eager and lazy.
   */
  static double[] alone() throws Exception {
    System.out.printf(
        "%n=== 1a. one request at a time, in one transaction: remote call of %d ms, then one SELECT"
            + " by primary key%n",
        REMOTE_MS);
    System.out.printf("the SELECT alone takes %.2f ms%n", Db.alone());
    var held = new double[2];
    for (var v : List.of(A, B)) {
      var r = run(v, 0);
      held[v == A ? 0 : 1] = r[2];
      System.out.printf(
          "P3 %s held %.2f ms, mean of %.0f   (hikaricp usage, whole milliseconds: %.1f ms)%n",
          v, r[2], r[4], r[3]);
    }
    return held;
  }

  static void measured(double[] held) throws Exception {
    System.out.printf(
        "%n=== 1b and 2. %d requests at once, pool %d, remote call %d ms%n",
        REQUESTS, POOL, REMOTE_MS);
    System.out.printf(
        "in theory, held during the remote call:     %d x %.1f ms / %d = %.0f ms%n",
        REQUESTS, held[0], POOL, REQUESTS * held[0] / POOL);
    System.out.printf(
        "in theory, not held during the remote call: %d + %d x %.1f ms / %d = %.0f ms%n",
        REMOTE_MS, REQUESTS, held[1], POOL, REMOTE_MS + REQUESTS * held[1] / POOL);
    var all = List.of(A, B, C, D, E, F, G);
    var raw = new LinkedHashMap<Variant, List<double[]>>();
    for (var v : all) raw.put(v, new ArrayList<>());
    for (int round = 0; round < ROUNDS; round++)
      for (var v : round % 2 == 0 ? all : all.reversed()) raw.get(v).add(run(v, REQUESTS));
    raw.forEach((v, rows) -> {
      var p = v == A || v == B ? "P1" : v.manager.equals("jdbc") ? "P2" : v == G ? "P5" : "P4";
      System.out.printf("%s %s all done %s%n", p, v, show(rows, 0, 0));
      System.out.printf(
          "%s %s held     %s; mean wait %s; borrowed %s, at most %s at once%s%n",
          p,
          v,
          show(rows, 2, 1),
          list(rows, 1, 0),
          list(rows, 4, 0),
          list(rows, 5, 0),
          failed(rows));
    });
    compare("P1 JPA, eager / lazy", raw.get(A), raw.get(B));
    compare("P2 JDBC, eager / lazy", raw.get(C), raw.get(D));
    compare("P2 eager, JDBC / JPA", raw.get(C), raw.get(A));
    compare("P2 lazy, JDBC / JPA", raw.get(D), raw.get(B));
    compare("P4 SQL first, eager / lazy", raw.get(E), raw.get(F));
    compare("P5 eager, remote inside / outside", raw.get(A), raw.get(G));
    compare("P5 outside + eager / inside + lazy", raw.get(G), raw.get(B));
  }

  static void probes(ExecutorService threads) throws Exception {
    System.out.println(
        "\n"
            + "=== 3. no clocks: connections in use where the remote call would be / borrowed until"
            + " the end of the transaction");
    var columns = new LinkedHashMap<String, String[]>();
    columns.put("eager", new String[] {EAGER});
    columns.put("lazy", new String[] {LAZY});
    columns.put(
        "eager, Hibernate delays",
        new String[] {
          EAGER,
          "--spring.datasource.hikari.auto-commit=false",
          "--spring.jpa.properties.hibernate.connection.provider_disables_autocommit=true"
        });
    var old =
        new ArrayList<
            Future<List<String>>>(); // nothing is timed here, so these children may run together
    for (var how : List.of("plain", "wrapped"))
      old.add(threads.submit(() -> child("boot27", "Old", how, LAZY)));
    var answers = new LinkedHashMap<String, Future<List<String>>>();
    for (var c : columns.entrySet()) {
      var options = new ArrayList<>(List.of(c.getValue()));
      options.addAll(List.of(SIZE + "2", "--spring.datasource.hikari.connection-timeout=500"));
      answers.put(
          c.getKey(),
          threads.submit(() -> child("boot42", "Probes", options.toArray(String[]::new))));
    }
    var table = new LinkedHashMap<String, Map<String, String>>();
    for (var c : answers.entrySet())
      for (var line : c.getValue().get())
        if (line.startsWith("T ")) {
          var cells = line.substring(2).split(" \\| ");
          table.computeIfAbsent(cells[0], k -> new LinkedHashMap<>()).put(c.getKey(), cells[1]);
        }
    System.out.printf("%-66s%-10s%-10s%s%n", "", "eager", "lazy", "eager, Hibernate delays (P9)");
    table.forEach((label, row) -> {
      if (row.values().stream().allMatch(v -> v.length() < 9))
        System.out.printf(
            "%-66s%-10s%-10s%s%n",
            label, row.get("eager"), row.get("lazy"), row.get("eager, Hibernate delays"));
      else {
        System.out.println(label);
        row.forEach((mode, value) -> {
          if (!mode.contains("Hibernate") || label.contains("jpa"))
            System.out.printf("        %-25s%s%n", mode, value);
        });
      }
    });
    for (var o : old) o.get().stream().filter(l -> l.startsWith("P9")).forEach(System.out::println);
  }

  // --- child JVMs

  static double[] run(Variant v, int requests) throws Exception {
    var lines =
        child(
            "boot42",
            "Load",
            v.manager,
            v.order,
            "" + requests,
            "--spring.datasource.connection-fetch=" + v.fetch,
            SIZE + POOL);
    lines.stream().filter(l -> l.startsWith("FAILURE")).forEach(System.out::println);
    return Arrays.stream(
            lines.stream()
                .filter(l -> l.startsWith("R "))
                .findFirst()
                .orElseThrow()
                .substring(2)
                .split(" "))
        .mapToDouble(Double::parseDouble)
        .toArray();
  }

  static List<String> child(String lib, String main, String... args) throws Exception {
    List<Path> jars;
    try (var files = Files.list(JAR.resolveSibling("lib/" + lib))) {
      jars = files.sorted().toList();
    }
    // the jar itself names lib/boot42 in its manifest, the old version must not see that
    var classes = lib.equals("boot27") ? JAR.resolveSibling("classes") : JAR;
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Xmx512m",
                "-cp",
                classes + ":" + jars.stream().map(Path::toString).collect(Collectors.joining(":")),
                "lab.tx." + main));
    command.addAll(List.of(args));
    var process = new ProcessBuilder(command).redirectErrorStream(true).start();
    var hook = new Thread(process::destroyForcibly);
    Runtime.getRuntime().addShutdownHook(hook);
    var out = new String(process.getInputStream().readAllBytes()).lines().toList();
    if (process.waitFor() != 0)
      throw new IllegalStateException("child failed\n" + String.join("\n", out));
    Runtime.getRuntime().removeShutdownHook(hook);
    return out;
  }

  // --- numbers

  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    return (s.get((s.size() - 1) / 2) + s.get(s.size() / 2)) / 2;
  }

  static List<Double> column(List<double[]> rows, int i) {
    return rows.stream().map(r -> r[i]).toList();
  }

  static String list(List<double[]> rows, int i, int digits) {
    return column(rows, i).stream()
        .map(d -> ("%." + digits + "f").formatted(d))
        .collect(Collectors.joining("/"));
  }

  static String show(List<double[]> rows, int i, int digits) {
    var s = column(rows, i).stream().mapToDouble(d -> d).summaryStatistics();
    var f = "%." + digits + "f";
    return ("median " + f + " ms, range " + f + " .. " + f + ", raw %s")
        .formatted(median(column(rows, i)), s.getMin(), s.getMax(), list(rows, i, digits));
  }

  static String failed(List<double[]> rows) {
    double sum = column(rows, 6).stream().mapToDouble(d -> d).sum();
    return sum == 0 ? "" : ", FAILED REQUESTS " + (int) sum;
  }

  static void compare(String what, List<double[]> x, List<double[]> y) {
    var a = column(x, 0).stream().mapToDouble(d -> d).summaryStatistics();
    var b = column(y, 0).stream().mapToDouble(d -> d).summaryStatistics();
    boolean overlap = a.getMin() <= b.getMax() && b.getMin() <= a.getMax();
    System.out.printf(
        "%s: %s%n",
        what,
        overlap
            ? "ranges overlap, no difference"
            : "%.2f times".formatted(median(column(x, 0)) / median(column(y, 0))));
  }

  static void load(String when) {
    System.out.printf(
        "load average %s: %.2f%n",
        when, ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }
}
