package lab.orm;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;

/**
 * The same four tasks with Spring Data JPA, Spring Data JDBC, JdbcClient and MyBatis. Each version
 * runs in a JVM of its own. LAB_SMALL=1 for a quick look, LAB_SQL=1 prints every statement of the
 * first part.
 */
public class Main {
  static final List<String> STACKS = List.of("jpa", "datajdbc", "client", "mybatis");
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL")),
      SQL = "1".equals(System.getenv("LAB_SQL"));
  static int problems;

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      Child.main(args);
      return;
    }
    var check = System.getenv("LAB_CHECK");
    try (var db = new Database()) {
      if (check != null) {
        ExerciseCheck.run(Path.of(check), db);
        return;
      }
      counts(db);
      Lines.print();
      probes(db);
      timing(db);
    }
    System.out.println(problems == 0 ? "\nALL FOUR VERSIONS AGREE" : "\nPROBLEMS: " + problems);
    if (problems > 0) System.exit(1);
  }

  // ---------------------------------------------------------------- 1. results and statements

  record Step(String label, String command) {}

  static final List<Step> STEPS =
      List.of(
          new Step("P2 rule: insert", "add"),
          new Step("P2 rule: read by id", "get 1"),
          new Step("P2 rule: change one column", "markup 1"),
          new Step("P2 rule: delete", "delete 2"),
          new Step("P3 quote: save with 5 offers", "save"),
          new Step("P3 quote: read with offers", "quote 1"),
          new Step("P4 quote: change one price", "price 1 1"),
          new Step("P6 search: no condition", "search 0"),
          new Step("P6 search: 1 condition", "search 1"),
          new Step("P6 search: 4 conditions", "search 2"),
          new Step("   report", "report"),
          new Step("   missing id: read", "get 999999"),
          new Step("   missing id: change rule", "markup 999999"),
          new Step("   missing id: change price", "price 999999 1"));

  static void counts(Database db) throws Exception {
    for (var options :
        List.of("", "&rewriteBatchedStatements=true", "&useLocalSessionState=true")) {
      System.out.println(
          "\n=== 1. SQL statements, and all commands including transaction handling"
              + (options.isEmpty()
                  ? ", connection string as in modern"
                  : ", with " + options.substring(1)));
      var answers = new TreeMap<String, List<String>>();
      var cells = new LinkedHashMap<String, List<String>>();
      var notes = new ArrayList<String>();
      for (var stack : STACKS) {
        db.seed(400);
        try (var child = new Proc(stack, options)) {
          if (options.isEmpty()) System.out.println("P1 " + stack + ": " + child.hello);
          db.awaitPool(10);
          for (var step : STEPS) {
            if (!options.isEmpty() && !List.of("add", "save").contains(step.command)) continue;
            if (!step.command.equals("save") && !step.command.equals("add"))
              child.ask(
                  step.command
                      .replace(" 1", " 3")
                      .replace("delete 2", "delete 4")); // first use may cost extra
            db.reset();
            var answer = child.ask(step.command);
            var c = db.commands();
            cells
                .computeIfAbsent(step.label, _ -> new ArrayList<>())
                .add(
                    c.sql()
                        - c.driver()
                        + (c.driver() == 0 ? "" : " +" + c.driver())
                        + " / "
                        + c.all());
            answers.computeIfAbsent(step.label, _ -> new ArrayList<>()).add(answer);
            if (SQL)
              db.texts()
                  .forEach(t -> System.out.println("   " + stack + " " + step.command + ": " + t));
          }
          if (options.isEmpty()) {
            answers.computeIfAbsent("tables afterwards", _ -> new ArrayList<>()).add(db.content());
            notes.add(
                "P4 "
                    + stack
                    + ": of the 5 offers of the changed quote, "
                    + db.lostCreatedAt()
                    + " lost their created_at, a column no class maps; offer ids now "
                    + db.offerIds());
          }
        }
      }
      System.out.printf(
          "%-34s%15s%15s%15s%15s   (SQL of the application +SQL the driver adds / all commands)%n",
          "", "jpa", "datajdbc", "client", "mybatis");
      cells.forEach((label, c) ->
          System.out.printf(
              "%-34s%15s%15s%15s%15s%n", label, c.get(0), c.get(1), c.get(2), c.get(3)));
      answers.forEach((label, a) -> {
        boolean same = a.stream().distinct().count() == 1;
        if (!same) {
          problems++;
          System.out.println("DIFFERENT " + label);
          a.forEach(x -> System.out.println("   " + x));
        }
      });
      System.out.println(
          "same results from all four: "
              + answers.size()
              + " comparisons"
              + (problems == 0 ? "" : ", " + problems + " DIFFERENT"));
      if (options.isEmpty())
        System.out.println(
            "   for example "
                + answers
                    .get("P6 search: 4 conditions")
                    .getFirst()
                    .replaceAll("(.{200}).*", "$1..."));
      notes.forEach(System.out::println);
    }
  }

  static void probes(Database db) throws Exception {
    System.out.println("\n=== 3. A column name that does not exist, and two more details");
    db.seed(400);
    try (var child = new Proc("probe", "")) {
      for (var name : Probes.NAMES) {
        child.ask("open " + name);
        db.reset();
        System.out.println(
            Probes.LABELS.get(name)
                + ": "
                + child.ask("call")
                + (name.startsWith("plain") ? ", commands " + db.commands() : ""));
      }
    }
  }

  // ---------------------------------------------------------------- 4. time

  static final Map<String, String> TIMED = new LinkedHashMap<>();

  static {
    TIMED.put("ping", "select 1, plain JDBC (control)");
    TIMED.put("get", "rule: read by id");
    TIMED.put("save", "quote: save with 5 offers");
    TIMED.put("quote", "quote: read with offers");
    TIMED.put("price", "quote: change one price");
    TIMED.put("search", "search: 4 conditions");
    TIMED.put("report", "report");
  }

  static void timing(Database db) throws Exception {
    int generations = SMALL ? 1 : 2,
        rounds = SMALL ? 2 : 5,
        warm = SMALL ? 200 : 2500,
        measure = SMALL ? 40 : 120;
    System.out.printf(
        "%n=== 4. P8 time per call in µs: one thread, %d JVMs per version, %d rounds each, median"
            + " of every %d ms, after %d ms of warm-up per task%n",
        generations, rounds, measure, warm);
    var rows = new TreeMap<String, Map<String, List<Double>>>();
    for (var op : TIMED.keySet())
      for (var s : STACKS)
        rows.computeIfAbsent(op, _ -> new LinkedHashMap<>()).put(s, new ArrayList<>());
    db.seed(4000);
    for (int g = 0; g < generations; g++) {
      var children = new HashMap<String, Proc>();
      try {
        // starting and warming up is not measured, so all four do it at the same time
        together(
            STACKS,
            s -> {
              var child = new Proc(s, "");
              synchronized (children) {
                children.put(s, child);
              }
            });
        for (var op : TIMED.keySet())
          together(STACKS, s -> children.get(s).ask("time " + op + " " + warm));
        db.trim();
        if (g == 0) theory(db, children);
        for (int r = 0; r < rounds; r++) {
          var order = new ArrayList<>(STACKS);
          Collections.rotate(order, -r);
          if (g % 2 == 1) Collections.reverse(order);
          for (var op : TIMED.keySet()) {
            for (var s : order)
              rows.get(op)
                  .get(s)
                  .add(Double.parseDouble(children.get(s).ask("time " + op + " " + measure)));
            if (op.equals("save")) db.trim();
          }
        }
      } finally {
        for (var c : children.values()) c.close();
      }
    }
    for (var op : TIMED.keySet()) {
      System.out.println(TIMED.get(op));
      var base = rows.get(op).get("client");
      rows.get(op)
          .forEach((s, v) -> {
            String verdict =
                s.equals("client")
                    ? ""
                    : Collections.max(v) < Collections.min(base)
                            || Collections.min(v) > Collections.max(base)
                        ? "x%.2f of client".formatted(median(v) / median(base))
                        : "no difference from client";
            System.out.printf(
                "   %-9s %7.0f [%.0f to %.0f]  %-26s %s%n",
                s,
                median(v),
                Collections.min(v),
                Collections.max(v),
                verdict,
                v.stream().map(x -> "%.0f".formatted(x)).toList());
          });
    }
  }

  interface Work {
    void on(String stack) throws Exception;
  }

  static void together(List<String> stacks, Work work) throws Exception {
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var running =
          stacks.stream()
              .map(s ->
                  threads.submit(() -> {
                    work.on(s);
                    return s;
                  }))
              .toList();
      for (var r : running) r.get();
    }
  }

  /** Before measuring: what the number of round trips alone would predict. */
  static void theory(Database db, Map<String, Proc> children) throws Exception {
    double trip =
        median(
            Arrays.asList(
                children.values().stream()
                    .map(c -> Double.parseDouble(c.ask("time ping 200")))
                    .toArray(Double[]::new)));
    System.out.printf(
        "one round trip takes %.0f µs; commands x round trip, without the work of the server and of"
            + " the framework:%n",
        trip);
    for (var op : TIMED.keySet()) {
      if (op.equals("ping")) continue;
      var line = new StringBuilder();
      for (var s : STACKS) {
        // all four pools are open here, but only one of them is working
        children.get(s).ask("once " + op);
        db.reset();
        children.get(s).ask("once " + op);
        int n = db.commands().all();
        line.append(" %s %d = %.0f".formatted(s, n, n * trip));
      }
      System.out.printf("   %-28s%s%n", TIMED.get(op), line);
    }
    db.trim();
  }

  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    int n = s.size();
    return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
  }
}
