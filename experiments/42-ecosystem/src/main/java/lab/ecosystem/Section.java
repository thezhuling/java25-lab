package lab.ecosystem;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The output and the results of one component. */
class Section {
  interface Body {
    void run(Section section) throws Exception;
  }

  final String name;
  final List<String> lines = new ArrayList<>();

  /** Per row of the final table: how many required checks passed and how many there were. */
  final Map<String, int[]> results = new TreeMap<>();

  private final Body body;
  private final boolean live;
  double seconds;

  Section(String name, boolean live, Body body) {
    this.name = name;
    this.live = live;
    this.body = body;
  }

  Section run() {
    var start = System.nanoTime();
    print("\n== " + name);
    try {
      body.run(this);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      // one component must not hide the others
      check(name, "NEED", "", "the section ran to its end", false, "" + e);
    }
    seconds = Main.since(start);
    print("   %s took %.0f s".formatted(name, seconds));
    return this;
  }

  void need(String row, String id, String what, boolean ok, String detail) {
    check(row, "NEED", id, what, ok, detail);
  }

  void control(String row, String id, String what, boolean ok, String detail) {
    check(row, "CTRL", id, what, ok, detail);
  }

  void info(String id, String what, String detail) {
    print("%-8s info    %s: %s".formatted(id, what, detail));
  }

  private void check(String row, String kind, String id, String what, boolean ok, String detail) {
    var count = results.computeIfAbsent(row, k -> new int[2]);
    count[1]++;
    if (ok) count[0]++;
    print(
        "%-8s %s %s: %s"
            .formatted(
                id,
                (ok ? "ok     " : "FAILED ") + (kind.equals("CTRL") ? "control," : "").strip(),
                what,
                detail));
  }

  /** A child that prints its own checks. */
  void oneShot(String row, Child.Setup setup, String... arguments) throws Exception {
    var child = new Child(setup, arguments);
    var exit = child.finish(120);
    int seen = 0;
    for (var line : child.log) {
      if (!line.startsWith("@")) continue;
      seen++;
      var f = line.split("\\|", 5);
      if (f[0].equals("@INFO")) info(f[1], f[3], f[4]);
      else check(row, f[0].substring(1), f[1], f[3], f[2].equals("ok"), f[4]);
    }
    if (exit != 0 || seen == 0) {
      check(row, "NEED", "", "the program ended normally", false, "exit code " + exit);
      print(child.tail());
    }
    warnings(child);
  }

  /** The JDK prints these once per JVM, whoever causes them. */
  void warnings(Child child) {
    synchronized (child.log) {
      child.log.stream()
          .filter(l -> l.startsWith("WARNING: ") && l.contains("has been called by"))
          .distinct()
          .forEach(l -> info("JDK", "warning", Main.clean(l.substring(9))));
    }
  }

  synchronized void print(String line) {
    lines.add(line);
    if (live) System.out.println(line);
  }

  void flush() {
    if (!live) lines.forEach(System.out::println);
  }
}
