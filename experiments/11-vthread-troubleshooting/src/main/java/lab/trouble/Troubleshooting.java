package lab.trouble;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Every fault runs in a JVM of its own and is looked at from outside. The result is what a tool
 * shows, not how long it takes, so there is only one size. LAB_FAULT=A, B or C starts the exercise
 * instead: do not read Blind.java before you are done. JDK 21 is looked up, LAB_OLDER_JDK25 may
 * point to a 25.0.2 or older. What is missing is skipped.
 */
public class Troubleshooting {
  static final Path JDK25 = Path.of(System.getProperty("java.home"));
  static Path jdk21, older25;

  public static void main(String[] args) throws Exception {
    var fault = System.getenv("LAB_FAULT");
    if (fault != null && !fault.isBlank()) {
      Blind.run(fault.strip().toUpperCase());
      return;
    }

    long t0 = System.nanoTime();
    Child.dir = Files.createTempDirectory("trouble").toRealPath();
    jdk21 = findJdk21();
    older25 =
        System.getenv("LAB_OLDER_JDK25") == null ? null : Path.of(System.getenv("LAB_OLDER_JDK25"));
    for (var jdk : jdks()) System.out.println("JDK " + version(jdk));
    if (jdk21 == null) System.out.println("JDK 21 not found, skipped");
    if (older25 == null) System.out.println("LAB_OLDER_JDK25 not set, skipped");
    try {
      section("1 a virtual thread on a carrier and one without, in both kinds of dump");
      for (var jdk : jdks()) states(jdk);
      section("2 deadlock: what finds it");
      deadlocks();
      section("3 piling up: two dumps, 3 s apart");
      for (var kind : List.of("leak", "saturated", "lost-permits")) twoDumps(kind);
      section("4 the same faults in JFR");
      jfr();
      section("5 which virtual threads are in the dump at all");
      tracked();
      section("6 the scheduler");
      scheduler();
    } finally {
      try (var files = Files.walk(Child.dir)) {
        for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
      }
    }
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1

  static void states(Path jdk) throws Exception {
    try (var child = new Child(jdk, List.of(), "states", "virtual")) {
      var old = child.jstack();
      var print = child.jcmd("Thread.print");
      var dump = child.dump();
      for (var name : List.of("spinning", "sleeping", "sleeping-no-lock")) {
        var t = dump.named(name);
        var method = name.equals("spinning") ? "Faults.spin" : "Faults.sleep";
        System.out.printf(
            "P1 %-9s %-17s jstack: id %-3s our frames %-3s Thread.print: id %-3s   dump_to_file:"
                + " yes, state %s%n",
            version(jdk),
            name,
            yes(mentions(old, t.tid())),
            yes(hasFrames(old, t.tid(), method)),
            yes(mentions(print, t.tid())),
            t.state());
        System.out.printf(
            "P4 %-9s %-17s owns %s, carrier %s%n",
            version(jdk),
            name,
            t.owns(),
            t.carrier() == null ? "not in the dump" : "#" + t.carrier());
      }
      var spinning = dump.named("spinning");
      show(
          "P1 " + version(jdk) + " jstack",
          block(old, l -> l.contains("virtual thread #" + spinning.tid()), 3, 14));
    }
  }

  static boolean mentions(List<String> lines, long tid) {
    return lines.stream().anyMatch(l -> l.matches("(?i).*virtual thread #" + tid + "\\b.*"));
  }

  /** Is there a frame of ours after the line that names this thread, before the next thread? */
  static boolean hasFrames(List<String> lines, long tid, String method) {
    boolean inside = false;
    for (var l : lines) {
      if (l.matches("(?i).*virtual thread #" + tid + "\\b.*")) inside = true;
      else if (l.startsWith("\"")) inside = false;
      if (inside && l.contains(method)) return true;
    }
    return false;
  }

  // --- 2

  static void deadlocks() throws Exception {
    for (var lock : List.of("monitor", "lock"))
      for (var kind : List.of("platform", "virtual", "mixed")) deadlock(JDK25, kind, lock);
    if (older25 != null)
      for (var lock : List.of("monitor", "lock")) deadlock(older25, "virtual", lock);
    if (jdk21 != null) for (var lock : List.of("monitor", "lock")) deadlock(jdk21, "virtual", lock);
  }

  static void deadlock(Path jdk, String kind, String lock) throws Exception {
    try (var child = new Child(jdk, List.of(), "deadlock", kind, lock)) {
      var old = child.jstack();
      var dump = child.dump();
      System.out.printf(
          "P2 %-9s %-8s %-7s jstack says deadlock: %-3s  jstack mentions: %s "
              + " findDeadlockedThreads: %s%n",
          version(jdk),
          kind,
          lock,
          yes(old.stream().anyMatch(l -> l.contains("Java-level deadlock"))),
          inJstack(old, dump.named("order-1")) + ", " + inJstack(old, dump.named("refund-1")),
          child.ask('d'));
      System.out.printf(
          "P3 %-9s %-8s %-7s dump_to_file says deadlock: %-3s  what our Dump.cycle() makes of it:"
              + " %s%n",
          version(jdk),
          kind,
          lock,
          yes(dump.json().lines().anyMatch(l -> l.contains("deadlock") && !l.contains("Faults"))),
          dump.cycle());
      if (kind.equals("mixed"))
        show(
            "P2 " + version(jdk) + " mixed jstack",
            block(old, l -> l.startsWith("\"refund-1\""), 0, 9));
      if (jdk == jdk21 && lock.equals("monitor"))
        show(
            "P2 " + version(jdk) + " jstack",
            block(old, l -> l.contains("virtual thread #" + dump.named("order-1").tid()), 1, 3));
      if (kind.equals("virtual")) {
        var plain = child.dumpFile("plain").lines().toList();
        show("P3 " + version(jdk) + " plain", block(plain, l -> l.contains("\"order-1\""), 0, 12));
        if (jdk == JDK25 && lock.equals("lock") || jdk == jdk21 && lock.equals("monitor"))
          show("P3 " + version(jdk) + " json", dump.named("order-1").json().lines().toList());
      }
    }
  }

  /**
   * Platform threads are listed by name, a mounted virtual thread only as the number its carrier is
   * carrying.
   */
  static String inJstack(List<String> old, Dump.T t) {
    boolean byName = old.stream().anyMatch(l -> l.startsWith("\"" + t.name() + "\""));
    return t.name() + " " + (byName ? "by name" : mentions(old, t.tid()) ? "by number" : "no");
  }

  // --- 3

  static void twoDumps(String kind) throws Exception {
    try (var child = new Child(JDK25, List.of(), kind, "virtual")) {
      var a = child.dump().places();
      Thread.sleep(3000);
      var b = child.dump().places();
      var all = new TreeMap<>(a);
      b.forEach(all::putIfAbsent);
      for (var place : all.keySet()) {
        var before = ids(a.get(place));
        var after = ids(b.get(place));
        long same = after.stream().filter(before::contains).count();
        System.out.printf(
            "P7 %-13s %-16s threads %3d -> %3d   still there %3d, gone %3d, new %3d%n",
            kind,
            place,
            before.size(),
            after.size(),
            same,
            before.size() - same,
            after.size() - same);
      }
      var one =
          b.values().stream()
              .flatMap(List::stream)
              .filter(t -> t.waitsFor() != null)
              .findFirst()
              .orElseThrow();
      System.out.printf(
          "P7 %-13s one of them: %s %s waits for %s, owner %s%n",
          kind, one, one.state(), one.waitsFor(), one.owner() == null ? "none" : one.owner());
    }
  }

  static List<Long> ids(List<Dump.T> threads) {
    return threads == null ? List.of() : threads.stream().map(Dump.T::tid).toList();
  }

  // --- 4

  static void jfr() throws Exception {
    for (var jdk : jdk21 == null ? List.of(JDK25) : List.of(JDK25, jdk21)) {
      record(jdk, false, "wait-ends", "platform", "monitor");
      record(jdk, false, "wait-ends", "virtual", "monitor");
      record(jdk, false, "wait-ends", "platform", "lock");
      record(jdk, false, "wait-ends", "virtual", "lock");
    }
    record(JDK25, false, "deadlock", "virtual", "monitor");
    record(JDK25, false, "deadlock", "virtual", "lock");
    record(JDK25, false, "deadlock", "platform", "monitor");
    record(JDK25, false, "saturated", "virtual");
    record(JDK25, false, "saturated", "platform");
    record(JDK25, false, "leak", "virtual");
    record(JDK25, false, "leak", "platform");
    record(JDK25, true, "leak", "virtual");
    record(JDK25, true, "saturated", "virtual");
  }

  /** The recording starts with the JVM, and is dumped while the fault is still there. */
  static void record(Path jdk, boolean startAndEnd, String... args) throws Exception {
    var prediction = args[0].equals("deadlock") || args[0].equals("wait-ends") ? "P5" : "P8";
    var options =
        "-XX:StartFlightRecording:name=fault"
            + (startAndEnd
                ? ",jdk.VirtualThreadStart#enabled=true,jdk.VirtualThreadEnd#enabled=true"
                : "");
    try (var child = new Child(jdk, List.of(options), args)) {
      Thread.sleep(1000);
      var file = Child.dir.resolve("fault-" + Child.files++ + ".jfr");
      child.jcmd("JFR.dump", "name=fault", "filename=" + file);
      var events = RecordingFile.readAllEvents(file);
      var what = version(jdk) + " " + String.join(" ", args);
      if (startAndEnd) {
        startsAndEnds(prediction, what, events);
        return;
      }
      var counts = new LinkedHashMap<String, Long>();
      for (var name :
          List.of(
              "jdk.JavaMonitorEnter",
              "jdk.ThreadPark",
              "jdk.ThreadSleep",
              "jdk.VirtualThreadPinned",
              "jdk.VirtualThreadSubmitFailed",
              "lab.PermitWait"))
        counts.put(
            name.substring(4),
            events.stream()
                .filter(e -> e.getEventType().getName().equals(name) && fromFault(e))
                .count());
      System.out.printf("%s %-35s events of the business threads: %s%n", prediction, what, counts);
      events.stream()
          .filter(e ->
              List.of("jdk.JavaMonitorEnter", "jdk.ThreadPark", "lab.PermitWait")
                      .contains(e.getEventType().getName())
                  && fromFault(e))
          .collect(
              Collectors.groupingBy(
                  e -> e.getEventType().getName() + " in " + ours(e),
                  TreeMap::new,
                  Collectors.toList()))
          .forEach((k, v) ->
              System.out.printf(
                  "%s %-35s   %s: %d, longest %d ms%n",
                  prediction,
                  what,
                  k,
                  v.size(),
                  v.stream().mapToLong(e -> e.getDuration().toMillis()).max().orElse(0)));
      if (args[0].equals("deadlock")) {
        var texts =
            events.stream()
                .filter(e -> e.getEventType().getName().equals("jdk.ThreadDump"))
                .map(e -> e.getString("result"))
                .toList();
        System.out.printf(
            "P5 %-35s jdk.ThreadDump events: %d, one of them names order-1: %s, says deadlock:"
                + " %s%n",
            what,
            texts.size(),
            yes(texts.stream().anyMatch(t -> t.contains("order-1"))),
            yes(texts.stream().anyMatch(t -> t.contains("Java-level deadlock"))));
      }
    }
  }

  static void startsAndEnds(String prediction, String what, List<RecordedEvent> events) {
    var open = new HashSet<Long>();
    int starts = 0, ends = 0;
    List<String> stack = List.of();
    for (var e : events)
      if (e.getEventType().getName().equals("jdk.VirtualThreadStart")) {
        starts++;
        open.add(e.getLong("javaThreadId"));
        if (e.getStackTrace() != null)
          stack =
              e.getStackTrace().getFrames().stream()
                  .map(f -> f.getMethod().getType().getName() + "." + f.getMethod().getName())
                  .toList();
      }
    for (var e : events)
      if (e.getEventType().getName().equals("jdk.VirtualThreadEnd")) {
        ends++;
        open.remove(e.getLong("javaThreadId"));
      }
    System.out.printf(
        "%s %-35s Start %d, End %d, started and not ended %d; stack of a Start event: %s%n",
        prediction, what, starts, ends, open.size(), stack);
  }

  /**
   * Not the threads that only drive the experiment. An event without a stack or a name counts as
   * well.
   */
  static boolean fromFault(RecordedEvent e) {
    var t = e.getThread();
    if (t == null) return true;
    var name = String.valueOf(t.getJavaName());
    return !name.equals("main")
        && !name.equals("traffic")
        && (t.isVirtual()
            || name.matches("(order|refund|holder|waiter|request|early)-.*")
            || ours(e) != null);
  }

  /** Name of the innermost method of the faulty program in the stack of an event. */
  static String ours(RecordedEvent e) {
    return e.getStackTrace() == null
        ? null
        : e.getStackTrace().getFrames().stream()
            .filter(f ->
                f.isJavaFrame()
                    && f.getMethod().getType().getName().startsWith("lab.trouble.child."))
            .map(f -> f.getMethod().getName())
            .findFirst()
            .orElse(null);
  }

  // --- 5

  static void tracked() throws Exception {
    for (var options : List.of(List.<String>of(), List.of("-Djdk.trackAllThreads=false"))) {
      try (var child = new Child(JDK25, options, "started", "virtual")) {
        var json = child.dumpFile("json");
        var label = "P6 " + (options.isEmpty() ? "default" : options.getFirst());
        for (var part : json.split("(?=\\{\\s*\"container\": )")) {
          var container = Pattern.compile("\"container\": \"([^\"]+)\"").matcher(part);
          if (!container.find()) continue;
          var virtual =
              Dump.parse(part).threads().stream()
                  .filter(Dump.T::virtual)
                  .map(t -> "\"" + t.name() + "\"")
                  .sorted()
                  .toList();
          if (virtual.isEmpty() && !container.group(1).equals("<root>")) continue;
          var count = Pattern.compile("\"threadCount\": \"?(\\d+)").matcher(part);
          System.out.printf(
              "%s: container %s, virtual threads listed %d %s, all threads listed %d, threadCount"
                  + " %s%n",
              label,
              container.group(1).replace("java.util.concurrent.", ""),
              virtual.size(),
              virtual,
              Dump.parse(part).threads().size(),
              count.find() ? count.group(1) : "?");
        }
        if (options.isEmpty())
          show(
              "P6 plain",
              child
                  .dumpFile("plain")
                  .lines()
                  .filter(l -> l.contains("\" virtual"))
                  .limit(4)
                  .toList());
        if (options.isEmpty())
          show(
              "P6 -format=text",
              child
                  .jcmd(
                      "Thread.dump_to_file",
                      "-format=text",
                      Child.dir.resolve("text.txt").toString())
                  .stream()
                  .limit(4)
                  .toList());
      }
    }
  }

  // --- 6

  static void scheduler() throws Exception {
    for (var kind :
        List.of("deadlock virtual monitor", "leak virtual", "saturated virtual", "busy virtual")) {
      var options =
          kind.startsWith("busy")
              ? List.of("-Djdk.virtualThreadScheduler.parallelism=2")
              : List.<String>of();
      try (var child = new Child(JDK25, options, kind.split(" "))) {
        System.out.printf("P9 %-24s MXBean: %s%n", kind, child.ask('s'));
        show(
            "P9 " + kind.split(" ")[0] + " vthread_scheduler",
            child.jcmd("Thread.vthread_scheduler"));
        if (kind.startsWith("leak"))
          show("P9 vthread_pollers", child.jcmd("Thread.vthread_pollers"));
      }
    }
    for (var jdk : jdks())
      try (var child = new Child(jdk, List.of(), "started", "virtual")) {
        System.out.printf(
            "P9 %-9s jcmd help lists: %s; MXBean: %s%n",
            version(jdk),
            child.jcmd("help").stream().filter(l -> l.startsWith("Thread.")).toList(),
            child.ask('s'));
      }
  }

  // --- helpers

  static List<Path> jdks() {
    return Stream.of(JDK25, older25, jdk21).filter(j -> j != null).toList();
  }

  static String yes(boolean b) {
    return b ? "yes" : "no";
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }

  static void show(String label, List<String> lines) {
    lines.stream()
        .filter(l -> !l.isBlank())
        .forEach(l -> System.out.println(label + " | " + l.replace(Child.dir + "/", "")));
  }

  static List<String> block(
      List<String> lines, java.util.function.Predicate<String> start, int before, int n) {
    for (int i = 0; i < lines.size(); i++)
      if (start.test(lines.get(i)))
        return lines.subList(Math.max(0, i - before), Math.min(lines.size(), i + n));
    return List.of("not found");
  }

  static String version(Path jdk) {
    try {
      return Files.readAllLines(jdk.resolve("release")).stream()
          .filter(l -> l.startsWith("JAVA_VERSION="))
          .findFirst()
          .orElseThrow()
          .replaceAll("JAVA_VERSION=|\"", "");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static Path findJdk21() throws Exception {
    String home = System.getenv("JAVA21_HOME");
    var macOs = Path.of("/usr/libexec/java_home");
    if (home == null && Files.isExecutable(macOs)) {
      var p =
          new ProcessBuilder(macOs.toString(), "-F", "-v", "21")
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      var found = new String(p.getInputStream().readAllBytes()).strip();
      if (p.waitFor() == 0) home = found;
    }
    return home != null && Files.isExecutable(Path.of(home, "bin/java")) ? Path.of(home) : null;
  }
}
