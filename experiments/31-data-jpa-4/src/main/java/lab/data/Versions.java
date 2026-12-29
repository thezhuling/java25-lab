package lab.data;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/** Parts 3 to 5: the same queries on Boot 3.5 and Boot 4.0, one JVM per variant. */
class Versions {
  static final String H2 = "jdbc:h2:mem:lab;DB_CLOSE_DELAY=-1";

  /**
   * how: derived, jpql or criteria. noCopy sets hibernate.criteria.copy_tree=false, nothing else.
   */
  record Variant(String boot, String how, boolean noCopy) {
    @Override
    public String toString() {
      return boot + " " + how + (noCopy ? ", copy_tree=false" : "");
    }
  }

  static final Variant OLD = new Variant("3.5", "derived", false),
      OLD_JPQL = new Variant("3.5", "jpql", false),
      OLD_NO_COPY = new Variant("3.5", "derived", true),
      OLD_CRITERIA = new Variant("3.5", "criteria", false),
      NEW = new Variant("4.0", "derived", false),
      NEW_JPQL = new Variant("4.0", "jpql", false),
      NEW_CRITERIA = new Variant("4.0", "criteria", false);
  static final List<Variant>
      ALL = List.of(OLD, OLD_JPQL, OLD_NO_COPY, OLD_CRITERIA, NEW, NEW_JPQL, NEW_CRITERIA),
      FOUR = List.of(OLD, OLD_JPQL, NEW, NEW_JPQL);

  static double saved; // µs per derived query on H2, 4.0 against 3.5

  static Proc start(Variant v, String url, String user, String password) throws Exception {
    var folder = Main.TARGET.resolve("boot-" + v.boot);
    var command =
        new ArrayList<>(
            List.of(
                "-Xmx512m",
                "-cp",
                folder.resolve("classes") + File.pathSeparator + folder.resolve("lib") + "/*",
                "lab.compare.Compare",
                v.how,
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=" + user,
                "--spring.datasource.password=" + password,
                "--spring.datasource.hikari.maximum-pool-size=" + Main.POOL));
    if (v.noCopy) command.add("--spring.jpa.properties.hibernate.criteria.copy_tree=false");
    return new Proc(command);
  }

  interface Work {
    void on(Variant v) throws Exception;
  }

  static void together(List<Variant> variants, Work work) throws Exception {
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var running =
          variants.stream()
              .map(v ->
                  threads.submit(() -> {
                    work.on(v);
                    return v;
                  }))
              .toList();
      for (var r : running) r.get();
    }
  }

  static void run(Database db) throws Exception {
    System.out.println(
        "\n"
            + "=== 3. Boot 3.5 and 4.0: the same four queries by method name (derived), as @Query"
            + " (jpql), and as a CriteriaQuery that is built once (criteria)");
    var h2 = measure(ALL, null);
    System.out.println("\n=== 4. H2 in memory, one thread: mostly the work of the framework");
    report(h2);
    pair("P4 3.5: derived against jpql", h2, OLD, OLD_JPQL);
    pair("P4 4.0: derived against jpql", h2, NEW, NEW_JPQL);
    pair("P4 derived: 3.5 against 4.0", h2, OLD, NEW);
    pair("P4 jpql: 3.5 against 4.0", h2, OLD_JPQL, NEW_JPQL);
    pair("P5 3.5: derived with copy_tree=false against jpql", h2, OLD_NO_COPY, OLD_JPQL);
    pair("P5 3.5: derived against derived with copy_tree=false", h2, OLD, OLD_NO_COPY);
    pair("P5 3.5: criteria by hand against derived", h2, OLD_CRITERIA, OLD);
    pair("P5 4.0: criteria by hand against jpql", h2, NEW_CRITERIA, NEW_JPQL);
    saved = Stats.median(h2.get(OLD)) - Stats.median(h2.get(NEW));
    if (Stats.overlap(h2.get(OLD), h2.get(NEW)))
      System.out.println(
          "the ranges of 3.5 derived and 4.0 derived overlap, so the theory in part 5 means"
              + " nothing");

    Main.elapsed();
    System.out.println(
        "\n"
            + "=== 5. MySQL on this machine, one thread: the framework plus a round trip and the"
            + " work of the database");
    var mysql = measure(FOUR, db);
    double now = Stats.median(mysql.get(NEW));
    report(mysql);
    pair("P6 3.5: derived against jpql", mysql, OLD, OLD_JPQL);
    pair("P6 4.0: derived against jpql", mysql, NEW, NEW_JPQL);
    pair("P6 derived: 3.5 against 4.0", mysql, OLD, NEW);
    pair("P6 jpql: 3.5 against 4.0", mysql, OLD_JPQL, NEW_JPQL);
    System.out.printf(
        "P6 throughput of derived queries, 4.0 against 3.5: %+.0f%% by the medians%s%n",
        100 * (Stats.median(mysql.get(OLD)) / now - 1),
        Stats.overlap(mysql.get(OLD), mysql.get(NEW))
            ? ", but no difference, the ranges overlap"
            : "");
  }

  static void report(Map<Variant, List<Double>> times) {
    times.forEach((v, raw) -> System.out.printf("   %-28s µs per query: %s%n", v, Stats.text(raw)));
  }

  static void pair(String label, Map<Variant, List<Double>> times, Variant a, Variant b) {
    System.out.printf("%-54s %s%n", label, Stats.compare(times.get(a), times.get(b)));
  }

  static Map<Variant, List<Double>> measure(List<Variant> variants, Database db) throws Exception {
    boolean h2 = db == null;
    int generations = Main.SMALL ? 1 : 2,
        rounds = Main.SMALL ? 2 : 4,
        warm = Main.SMALL ? 500 : 6000,
        measure = Main.SMALL ? 100 : h2 ? 400 : 700;
    var times = new LinkedHashMap<Variant, List<Double>>();
    for (var v : variants) times.put(v, new ArrayList<>());
    for (int g = 0; g < generations; g++) {
      var children = Collections.synchronizedMap(new LinkedHashMap<Variant, Proc>());
      try {
        // starting and warming up is not measured, so all do it at the same time
        together(
            variants,
            v ->
                children.put(
                    v, h2 ? start(v, H2, "sa", "") : start(v, Database.URL, "root", "lab")));
        if (h2) together(variants, v -> children.get(v).ask("seed"));
        else {
          children.get(variants.getFirst()).ask("seed");
          db.run("analyze table lesson_31.flight");
        }
        if (g == 0) facts(variants, children, h2);
        together(variants, v -> children.get(v).ask(h2 ? "time " + warm : "warm " + warm + " 8"));
        if (g == 0 && !h2) {
          double now = Double.parseDouble(children.get(NEW).ask("time " + measure));
          System.out.printf(
              "in theory, before the rounds: 4.0 saves %.1f µs per query in part 4; one sample of"
                  + " 4.0 derived takes %.1f µs here, so 3.5 should take %.1f µs, and 4.0 has"
                  + " %.0f%% more throughput%n",
              saved, now, now + saved, 100 * saved / now);
        }
        if (g == 0 && h2)
          for (var v : variants)
            System.out.printf(
                "   %-28s allocates %s bytes per query%n",
                v, children.get(v).ask("bytes " + (Main.SMALL ? 2000 : 5000)));
        for (int r = 0; r < rounds; r++) {
          var order = new ArrayList<>(variants);
          Collections.rotate(order, -r);
          if (g % 2 == 1) Collections.reverse(order);
          for (var v : order)
            times.get(v).add(Double.parseDouble(children.get(v).ask("time " + measure)));
        }
      } finally {
        for (var c : children.values()) c.close();
      }
    }
    System.out.printf(
        "   %d JVMs per variant, %d rounds of %d ms each, after %d ms of warm-up%s; the first %d"
            + " values are from the first JVM%n",
        generations, rounds, measure, warm, h2 ? "" : " with 8 threads", rounds);
    return times;
  }

  static void facts(List<Variant> variants, Map<Variant, Proc> children, boolean h2)
      throws Exception {
    var results = variants.stream().map(v -> children.get(v).ask("results")).distinct().toList();
    System.out.println(
        (results.size() == 1 ? "same rows from all variants" : "DIFFERENT ROWS " + results)
            + (h2 ? ", H2" : ", MySQL"));
    if (!h2) return;
    for (var v : List.of(OLD, NEW))
      System.out.println("   Boot " + v.boot + ": " + children.get(v).ask("versions"));
    System.out.println(
        "   Boot 3.5 with the option: "
            + children.get(OLD_NO_COPY).ask("versions").replaceAll(".*; ", ""));
    for (var v : variants)
      System.out.printf(
          "P3 %-28s 100 calls of findByFlightNo, query plan cache: %s%n",
          v, children.get(v).ask("cache 100"));
    var texts = new LinkedHashMap<String, List<Variant>>();
    for (var v : variants)
      texts.computeIfAbsent(children.get(v).ask("sql"), _ -> new ArrayList<>()).add(v);
    texts.forEach((sql, by) ->
        System.out.println("   SQL of " + by + ":\n      " + sql.replace(" | ", "\n      ")));
  }
}
