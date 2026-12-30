package lab.aot;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.function.ToDoubleFunction;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/// The AOT cache of the JVM: what it saves, what it needs, and what makes it useless.
///
/// ```
/// LAB_PART=1 bin/lock bin/lesson 39-aot-cache
/// LAB_SMALL=1 bin/lesson 39-aot-cache
/// LAB_PART=2 bin/lesson 39-aot-cache
/// LAB_OPTIONAL=1 LAB_PART= bin/lesson 39-aot-cache
/// ```
///
/// `LAB_PART` picks from 1 timings and 2 what invalidates a cache. Only 1 needs the lock.
/// `LAB_OPTIONAL=1` adds the cache without its profiles, the recipe that stops at onRefresh, and
/// Spring's own AOT, and a cache with ZGC. Other JDKs 25 are looked up, or taken from `LAB_JDKS`,
/// homes separated by colons.
public class Main {
  static final boolean SMALL = System.getenv("LAB_SMALL") != null;
  static final int ROUNDS =
      Integer.parseInt(System.getenv().getOrDefault("LAB_ROUNDS", SMALL ? "1" : "5"));
  static final int REQUESTS = 1000;
  static final int TRAINING = 2000;
  static final String STRICT = "-XX:AOTMode=on";

  /** The same in training and use, and for the variants without a cache. */
  static final List<String> JVM =
      List.of("-Xms512m", "-Xmx512m", "-XX:+UseG1GC", "-XX:-UseCompactObjectHeaders");

  static final Path HOME = Path.of(System.getProperty("java.home"));
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final String NAME = JAR.getFileName().toString();
  static Path tmp;

  public static void main(String[] args) throws Exception {
    switch (args.length == 0 ? "" : args[0]) {
      case "app" -> App.main();
      case "fail" -> App.main("without a database");
      case "probe" -> Probe.run();
      default -> launcher();
    }
  }

  static void launcher() throws Exception {
    var check = System.getenv("LAB_CHECK");
    tmp = Files.createTempDirectory("lab39").toRealPath();
    int exit = 0;
    try {
      if (check != null) exit = ModernCheck.run(Path.of(check));
      else experiments();
    } finally {
      delete(tmp);
    }
    System.exit(exit);
  }

  static void experiments() throws Exception {
    var parts = System.getenv().getOrDefault("LAB_PART", "12");
    machine();
    long start = System.nanoTime();
    if (parts.contains("1")) timings();
    if (parts.contains("2")) invalidation();
    if (System.getenv("LAB_OPTIONAL") != null) optional();
    machine();
    System.out.printf("-- %.0f s%n", (System.nanoTime() - start) / 1e9);
  }

  static void machine() {
    System.out.printf(
        "JDK %s, load average %.2f%n",
        System.getProperty("java.runtime.version"),
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }

  static List<String> java(Path home, List<String> options, String... rest) {
    var command = new ArrayList<>(List.of(home.resolve("bin/java").toString()));
    command.addAll(JVM);
    command.addAll(options);
    command.addAll(List.of(rest));
    return command;
  }

  static List<String> cache(Path file, String... more) {
    return Stream.concat(Stream.of("-XX:AOTCache=" + file), Stream.of(more)).toList();
  }

  static void extract(Path jar, Path to) throws Exception {
    extract(jar, to, java.time.ZoneId.systemDefault().getId());
  }

  static void extract(Path jar, Path to, String zone) throws Exception {
    try (var p =
        new Proc(
            null,
            List.of(
                HOME.resolve("bin/java").toString(),
                "-Djarmode=tools",
                "-Duser.timezone=" + zone,
                "-jar",
                jar.toString(),
                "extract",
                "--destination",
                to.toString()))) {
      if (p.end() != 0) throw new IllegalStateException(String.join("\n", p.output));
    }
  }

  // ---- training

  record Training(Path cache, double ready, double total, int exit, List<String> output) {}

  /** Up to the ready line, then requests or none, then SIGTERM. Only the requests differ. */
  static Training train(Path jar, Path cache, int requests, String... more) throws Exception {
    var options = new ArrayList<>(List.of("-XX:AOTCacheOutput=" + cache, "-Xlog:aot"));
    options.addAll(List.of(more));
    try (var p = new Proc(null, java(HOME, options, "-jar", jar.toString(), "app"))) {
      int port = p.port();
      double ready = (System.nanoTime() - p.started) / 1e6;
      if (requests > 0) Load.run(port, requests);
      int exit = p.stop();
      double total = (System.nanoTime() - p.started) / 1e6;
      if (!Files.exists(cache) || Files.size(cache) == 0)
        throw new IllegalStateException("no cache:\n" + String.join("\n", p.output));
      return new Training(cache, ready, total, exit, p.output);
    }
  }

  static double mb(Path file) throws Exception {
    return Files.size(file) / 1048576.0;
  }

  static void report(String id, String name, Training t) throws Exception {
    System.out.printf(
        "%s trained %-14s cache %.1f MB, ready after %.0f ms, with requests, stop and assembly"
            + " %.0f ms, exit code %d%n",
        id, name, mb(t.cache()), t.ready(), t.total(), t.exit());
    t.output().stream()
        .filter(l -> l.matches(".*(KlassTrainingData|MethodTrainingData)\\s+=.*"))
        .map(l -> l.replaceFirst("^(\\[[^]]*])+", "").replaceAll("\\s+", " ").strip())
        .distinct()
        .forEach(l -> System.out.println(id + "   profiles: " + l));
  }

  // ---- where the classes come from

  record Sources(int appCached, int appOther, int jdkCached, int jdkOther) {
    @Override
    public String toString() {
      return "libraries and application %d of %d from the cache, JDK %d of %d"
          .formatted(appCached, appCached + appOther, jdkCached, jdkCached + jdkOther);
    }
  }

  /** Reads a class+load log. Classes made at run time, such as lambdas, count as not cached. */
  static Sources sources(Path log) throws Exception {
    int[] n = new int[4];
    for (var line : Files.readAllLines(log)) {
      int at = line.indexOf(" source: ");
      if (at < 0) continue;
      var name = line.substring(line.lastIndexOf(' ', at - 1) + 1, at);
      boolean jdk = name.matches("(java|javax|jdk|sun|com\\.sun)\\..*");
      n[(jdk ? 2 : 0) + (line.contains("shared objects file") ? 0 : 1)]++;
    }
    return new Sources(n[0], n[1], n[2], n[3]);
  }

  static Sources prove(Path jar, List<String> options) throws Exception {
    var log = Files.createTempFile(tmp, "classes", ".log");
    var all = new ArrayList<>(options);
    all.add("-Xlog:class+load:file=" + log);
    try (var p = new Proc(null, java(HOME, all, "-jar", jar.toString(), "app"))) {
      Load.run(p.port(), 100);
      p.stop();
    }
    return sources(log);
  }

  // ---- 1

  record Variant(String name, Path jar, List<String> options) {}

  record Sample(double ready, double first, double all) {}

  static Sample measure(Variant v) throws Exception {
    try (var p = new Proc(null, java(HOME, v.options(), "-jar", v.jar().toString(), "app"))) {
      int port = p.port();
      double ready = (System.nanoTime() - p.started) / 1e6;
      var load = Load.run(port, REQUESTS);
      return new Sample(ready, load.firstMs(), load.allMs());
    }
  }

  /** From the JVM's own counters, before any cache exists: how much of the start is class work. */
  static void estimate(Path jar) throws Exception {
    try (var p = new Proc(null, java(HOME, List.of(), "-jar", jar.toString(), "app"))) {
      p.port();
      double ready = (System.nanoTime() - p.started) / 1e6;
      try (var jcmd =
          new Proc(
              null,
              List.of(
                  HOME.resolve("bin/jcmd").toString(),
                  "" + p.process.pid(),
                  "PerfCounter.print"))) {
        jcmd.end();
        ToDoubleFunction<String> ms =
            name ->
                jcmd.output.stream()
                    .filter(l -> l.startsWith("sun.cls." + name + "="))
                    .mapToDouble(l -> Long.parseLong(l.substring(l.indexOf('=') + 1)) / 1e6)
                    .findFirst()
                    .orElse(Double.NaN);
        double load = ms.applyAsDouble("appClassLoadTime");
        double link =
            ms.applyAsDouble("classLinkedTime.self") + ms.applyAsDouble("classVerifyTime.self");
        System.out.printf(
            "P2 estimate: ready after %.0f ms, of which loading classes %.0f ms and linking them"
                + " %.0f ms. If a cache removed just that, %.0f ms would be left (%+.0f%%)%n",
            ready, load, link, ready - load - link, -(load + link) / ready * 100);
      }
    }
  }

  static void timings() throws Exception {
    System.out.printf("%n== 1. Four ways to start the same service, %d rounds ==%n", ROUNDS);
    var app = tmp.resolve("app");
    long before = System.nanoTime();
    extract(JAR, app);
    System.out.printf("P1 extracting takes %.0f ms%n", (System.nanoTime() - before) / 1e6);
    var jar = app.resolve(NAME);
    estimate(jar);
    var startup = train(jar, tmp.resolve("startup.aot"), 0);
    var requests = train(jar, tmp.resolve("requests.aot"), TRAINING);
    report("P4", "startup only", startup);
    report("P4", "with requests", requests);
    var fat = train(JAR, tmp.resolve("fat.aot"), TRAINING);
    report("P5", "on the fat jar", fat);

    // the same files as "extracted", but the jar is a second younger than the cache expects
    var stale = copy(app, tmp.resolve("stale")).resolve(NAME);
    Files.setLastModifiedTime(
        stale, FileTime.fromMillis(Files.getLastModifiedTime(stale).toMillis() + 5000));

    var variants =
        List.of(
            new Variant("fat jar", JAR, List.of()),
            new Variant("extracted", jar, List.of()),
            new Variant("cache, startup only", jar, cache(startup.cache(), STRICT)),
            new Variant("cache, with requests", jar, cache(requests.cache(), STRICT)),
            new Variant("unusable cache", stale, cache(requests.cache())),
            new Variant("fat jar with a cache", JAR, cache(fat.cache(), STRICT)));
    System.out.println("P5 where the classes come from, after 100 requests, separate runs:");
    var sources = new LinkedHashMap<String, Sources>();
    for (var v : variants) sources.put(v.name(), prove(v.jar(), v.options()));
    sources.forEach((name, s) -> System.out.printf("P5   %-27s %s%n", name, s));
    for (var name : List.of("cache, startup only", "cache, with requests"))
      if (sources.get(name).appCached() < 5000)
        throw new IllegalStateException(name + " is not in use");
    for (var name : List.of("fat jar", "extracted", "unusable cache"))
      if (sources.get(name).appCached() > 0)
        throw new IllegalStateException(name + " uses a cache");
    System.out.println("P5 without an option, JDK classes come from the archive inside the JDK");

    // no other warm-up: by now all files are in the file cache and the load generator is compiled
    var samples = new LinkedHashMap<String, List<Sample>>();
    for (var v : variants) samples.put(v.name(), new ArrayList<>());
    for (int round = 0; round < ROUNDS; round++) {
      var order = new ArrayList<>(variants);
      Collections.rotate(order, round);
      if (round % 2 == 1) Collections.reverse(order);
      for (var v : order) samples.get(v.name()).add(measure(v));
    }
    table("process start to ready, ms", samples, Sample::ready);
    table("first request, ms", samples, Sample::first);
    table("first " + REQUESTS + " requests, ms", samples, Sample::all);
    table("start to the last of them, ms", samples, s -> s.ready() + s.all());
    compare("P1", "fat jar", "extracted", samples);
    compare("P2 P3", "extracted", "cache, startup only", samples);
    compare("P2 P3", "extracted", "cache, with requests", samples);
    compare("P2 P3", "cache, startup only", "cache, with requests", samples);
    compare("P5", "fat jar with a cache", "cache, with requests", samples);
    compare("P8", "extracted", "unusable cache", samples);
  }

  static double[] sorted(List<Sample> samples, ToDoubleFunction<Sample> metric) {
    return samples.stream().mapToDouble(metric).sorted().toArray();
  }

  static void table(
      String what, Map<String, List<Sample>> samples, ToDoubleFunction<Sample> metric) {
    System.out.println("   " + what);
    samples.forEach((name, list) -> {
      var s = sorted(list, metric);
      System.out.printf(
          "     %-21s median %6.0f, range %6.0f to %6.0f, rounds %s%n",
          name,
          s[s.length / 2],
          s[0],
          s[s.length - 1],
          list.stream()
              .map(x -> "%.0f".formatted(metric.applyAsDouble(x)))
              .collect(Collectors.joining(" ")));
    });
  }

  static void compare(String id, String from, String to, Map<String, List<Sample>> samples) {
    var metrics = new LinkedHashMap<String, ToDoubleFunction<Sample>>();
    metrics.put("ready", Sample::ready);
    metrics.put("first request", Sample::first);
    metrics.put("first " + REQUESTS, Sample::all);
    var text = new ArrayList<String>();
    metrics.forEach((name, metric) -> {
      double[] a = sorted(samples.get(from), metric), b = sorted(samples.get(to), metric);
      boolean apart = a[a.length - 1] < b[0] || b[b.length - 1] < a[0];
      double x = a[a.length / 2], y = b[b.length / 2];
      text.add(
          name
              + " "
              + (a.length < 3
                  ? "too few rounds"
                  : apart
                      ? "%+.0f ms (%+.0f%%)".formatted(y - x, (y - x) / x * 100)
                      : "no difference"));
    });
    System.out.printf("%s %s -> %s: %s%n", id, from, to, String.join(", ", text));
  }

  // ---- 2

  static Path base, baseCache;
  static int wrong;

  static void invalidation() throws Exception {
    System.out.println("\n== 2. What makes a cache useless ==");
    System.out.println(
        "   A small Spring program. \"cached\" are its own and library classes from the cache. JDK"
            + " are classes of the JDK from any archive.");
    base = tmp.resolve("base");
    extract(JAR, base);
    rewrite(base.resolve(NAME), '1', false); // so that a later rewrite differs in one byte only
    baseCache = trainProbe(HOME, base, List.of(), tmp.resolve("base.aot"));
    var jar = base.resolve(NAME).toString();
    var probe = List.of("-jar", jar, "probe");

    row("nothing changed", HOME, base, List.of(), probe, baseCache);

    boolean other = false;
    for (var home : jdks())
      if (!other && !version(home).equals(version(HOME))) {
        other = true;
        row("JDK " + version(home), home, base, List.of(), probe, baseCache);
      }
    if (!other) System.out.println("P6 skipped: no other JDK 25 here, set LAB_JDKS");
    twins();

    var touched = copy(base, tmp.resolve("touched"));
    touch(touched.resolve(NAME));
    row("jar: only the time", HOME, touched, List.of(), jar(touched), baseCache);
    var changed = copy(base, tmp.resolve("changed"));
    var time = Files.getLastModifiedTime(changed.resolve(NAME));
    rewrite(changed.resolve(NAME), '1', true);
    Files.setLastModifiedTime(changed.resolve(NAME), time);
    row("jar: one more file, same time", HOME, changed, List.of(), jar(changed), baseCache);
    var patched = copy(base, tmp.resolve("patched"));
    rewrite(patched.resolve(NAME), '2', false);
    if (Files.size(patched.resolve(NAME)) != Files.size(base.resolve(NAME)))
      System.out.println("P6 the next row is void, the sizes differ");
    Files.setLastModifiedTime(patched.resolve(NAME), time);
    System.out.println(
        "P6 the code in the next jar says version-2, without a cache it prints "
            + run(HOME, patched, List.of(), jar(patched)).answer());
    row("jar: code, same size+time", HOME, patched, List.of(), jar(patched), baseCache);
    var library = copy(base, tmp.resolve("library"));
    touch(lib(library, "spring-core"));
    row("library jar: only the time", HOME, library, List.of(), jar(library), baseCache);

    var again = List.of(tmp.resolve("first"), tmp.resolve("second"), tmp.resolve("elsewhere"));
    for (var directory : again) {
      extract(JAR, directory, directory.endsWith("elsewhere") ? "Etc/GMT+7" : "UTC");
      for (var file : List.of(directory.resolve(NAME), lib(directory, "spring-core")))
        System.out.printf(
            "P6 extracted: %s %d bytes, modified %s%n",
            clean(file.toString()), Files.size(file), Files.getLastModifiedTime(file));
      Thread.sleep(1500);
    }
    var first = trainProbe(HOME, again.getFirst(), List.of(), tmp.resolve("first.aot"));
    row("the same jar extracted again", HOME, base, List.of(), jar(again.get(1)), first);
    row("extracted in another time zone", HOME, base, List.of(), jar(again.get(2)), first);

    var extra = agentJar(tmp.resolve("extra.jar")).toString();
    var h2 = lib(base, "h2").toString();
    var main = "lab.aot.Main";
    row("-cp app", HOME, base, List.of(), List.of("-cp", jar, main, "probe"), baseCache);
    row(
        "-cp app:extra",
        HOME,
        base,
        List.of(),
        List.of("-cp", jar + ":" + extra, main, "probe"),
        baseCache);
    row(
        "-cp extra:app",
        HOME,
        base,
        List.of(),
        List.of("-cp", extra + ":" + jar, main, "probe"),
        baseCache);
    row(
        "-cp lib/h2:app (order)",
        HOME,
        base,
        List.of(),
        List.of("-cp", h2 + ":" + jar, main, "probe"),
        baseCache);

    for (var gc : List.of("Serial", "Parallel", "Shenandoah", "Z"))
      row("G1 -> " + gc, HOME, base, gc(gc), probe, baseCache);
    for (var gc : List.of("Shenandoah", "Z")) {
      var trained = trainProbe(HOME, base, gc(gc), tmp.resolve(gc + ".aot"));
      row(gc + " -> " + gc, HOME, base, gc(gc), probe, trained);
    }
    row("heap 512m -> 1g", HOME, base, List.of("-Xms1g", "-Xmx1g"), probe, baseCache);
    for (int m : new int[] {32, 16, 12}) {
      var heap = List.of("-Xms" + m + "m", "-Xmx" + m + "m");
      System.out.printf(
          "P7 heap of %d MB without a cache: exit %d%n", m, run(HOME, base, heap, probe).exit());
      row("heap 512m -> " + m + "m", HOME, base, heap, probe, baseCache);
    }
    row("compressed oops off", HOME, base, List.of("-XX:-UseCompressedOops"), probe, baseCache);
    var compact = List.of("-XX:+UseCompactObjectHeaders");
    row("compact headers off -> on", HOME, base, compact, probe, baseCache);
    row(
        "compact headers on -> on",
        HOME,
        base,
        compact,
        probe,
        trainProbe(HOME, base, compact, tmp.resolve("compact.aot")));

    row("another working directory", HOME, tmp, List.of(), probe, baseCache);
    row(
        "relative path to the jar",
        HOME,
        base,
        List.of(),
        List.of("-jar", NAME, "probe"),
        baseCache);
    var moved = copy(base, tmp.resolve("some/where/else"));
    row("directory moved, times kept", HOME, moved, List.of(), jar(moved), baseCache);
    var plain = copy(base, tmp.resolve("plain"));
    try (var files = Files.walk(plain)) {
      for (var f : files.filter(Files::isRegularFile).toList()) touch(f);
    }
    row("directory copied, new times", HOME, plain, List.of(), jar(plain), baseCache);

    row(
        "-javaagent that sees classes",
        HOME,
        base,
        List.of("-javaagent:" + extra),
        probe,
        baseCache);
    var agent = List.of("-javaagent:" + extra);
    var trained = trainProbe(HOME, base, agent, tmp.resolve("agent.aot"));
    row("the same agent in training", HOME, base, agent, probe, trained);
    row("no such cache file", HOME, base, List.of(), probe, tmp.resolve("missing.aot"));
    endings();
  }

  static List<String> gc(String name) {
    return List.of("-XX:-UseG1GC", "-XX:+Use" + name + "GC");
  }

  static List<String> jar(Path directory) {
    return List.of("-jar", directory.resolve(NAME).toString(), "probe");
  }

  /** The same version number from two vendors. Only possible if both are installed. */
  static void twins() throws Exception {
    var seen = new LinkedHashMap<String, Path>();
    for (var home : jdks()) {
      var number = version(home).replaceAll("[+ ].*", "");
      var twin = seen.putIfAbsent(number, home);
      if (twin == null || version(twin).equals(version(home))) continue;
      var trained = trainProbe(twin, base, List.of(), tmp.resolve("twin.aot"));
      row(version(twin) + " -> " + version(home), home, base, List.of(), jar(base), trained);
      return;
    }
    System.out.println("P6 skipped: no two builds with the same version number");
  }

  record Run(int exit, String answer, Sources sources, List<String> printed) {}

  static Run run(Path home, Path directory, List<String> options, List<String> rest)
      throws Exception {
    var log = Files.createTempFile(tmp, "classes", ".log");
    var all = new ArrayList<>(options);
    all.add("-Xlog:class+load:file=" + log);
    try (var p = new Proc(directory, java(home, all, rest.toArray(String[]::new)))) {
      int exit = p.end();
      var answer =
          p.output.stream()
              .filter(l -> l.startsWith("PROBE "))
              .map(l -> l.substring(6))
              .findFirst()
              .orElse("nothing");
      return new Run(
          exit,
          answer,
          sources(log),
          p.output.stream().filter(l -> !l.startsWith("PROBE ") && !l.isBlank()).toList());
    }
  }

  static void row(
      String name, Path home, Path directory, List<String> options, List<String> rest, Path cache)
      throws Exception {
    var normal = new ArrayList<>(options);
    normal.addAll(cache(cache));
    var strict = new ArrayList<>(normal);
    strict.add(STRICT);
    // at the same time, nothing is timed here
    var later = new FutureTask<>(() -> run(home, directory, strict, rest));
    Thread.startVirtualThread(later);
    var a = run(home, directory, normal, rest);
    var b = later.get();
    System.out.printf(
        "P6 P7 %-30s %-7s default: exit %d, %s, cached %d of %d, JDK %d of %d, %d lines printed;"
            + " strict: exit %d, cached %d, %d lines%n",
        name,
        a.sources().appCached() > 0 ? "USED" : "UNUSED",
        a.exit(),
        a.answer(),
        a.sources().appCached(),
        a.sources().appCached() + a.sources().appOther(),
        a.sources().jdkCached(),
        a.sources().jdkCached() + a.sources().jdkOther(),
        a.printed().size(),
        b.exit(),
        b.sources().appCached(),
        b.printed().size());
    for (var line : a.printed()) System.out.println("        default | " + clean(line));
    if (!b.printed().equals(a.printed()))
      for (var line : b.printed()) System.out.println("        strict  | " + clean(line));
  }

  /** No paths of this machine in the output. */
  static String clean(String line) {
    line = line.replace(tmp.toString(), "<tmp>");
    for (var home : jdks()) line = line.replace(home.toString(), "<jdk>");
    return line.replaceFirst("^\\[[0-9.]+s]", "");
  }

  static Path trainProbe(Path home, Path directory, List<String> options, Path cache)
      throws Exception {
    var all = new ArrayList<>(options);
    all.add("-XX:AOTCacheOutput=" + cache);
    try (var p = new Proc(directory, java(home, all, jar(directory).toArray(String[]::new)))) {
      int exit = p.end();
      if (exit != 0 || !Files.exists(cache))
        System.out.println(
            "P6 training wrote no cache, exit "
                + exit
                + ": "
                + clean(String.join(" | ", p.output)));
    }
    return cache;
  }

  /** How a training run may end. */
  static void endings() throws Exception {
    var jar = base.resolve(NAME).toString();
    for (var how : List.of("SIGTERM", "SIGKILL", "jcmd AOT.end_recording", "a failed start")) {
      var cache = tmp.resolve("end-" + how.replaceAll("\\W", "") + ".aot");
      try (var p =
          new Proc(
              null,
              java(
                  HOME,
                  List.of("-XX:AOTCacheOutput=" + cache),
                  "-jar",
                  jar,
                  how.equals("a failed start") ? "fail" : "app"))) {
        if (!how.equals("a failed start")) p.port();
        String more = "";
        long from = System.nanoTime();
        switch (how) {
          case "SIGTERM" -> p.process.toHandle().destroy();
          case "SIGKILL" -> p.process.toHandle().destroyForcibly();
          case "a failed start" -> {}
          default -> {
            try (var jcmd =
                new Proc(
                    null,
                    List.of(
                        HOME.resolve("bin/jcmd").toString(),
                        "" + p.process.pid(),
                        "AOT.end_recording"))) {
              jcmd.end();
              more =
                  "; it says \"%s\", cache there %s, the service still runs %s"
                      .formatted(jcmd.output.getLast(), Files.exists(cache), p.process.isAlive());
            }
            p.process.toHandle().destroy();
          }
        }
        int exit = p.end();
        System.out.printf(
            "P9 training ended by %-23s exit %d after %.0f ms, cache %s%s%n",
            how,
            exit,
            (System.nanoTime() - from) / 1e6,
            Files.exists(cache) ? "%.0f MB".formatted(mb(cache)) : "missing",
            more);
      }
    }
  }

  // ---- optional

  static void optional() throws Exception {
    System.out.printf("%n== 3. Optional, %d rounds ==%n", ROUNDS);
    var app = tmp.resolve("optional");
    extract(JAR, app);
    var jar = app.resolve(NAME);
    var spring = "-Dspring.aot.enabled=true";
    var requests = train(jar, tmp.resolve("o1.aot"), TRAINING);
    var both = train(jar, tmp.resolve("o2.aot"), TRAINING, spring);
    var refresh = tmp.resolve("o3.aot");
    try (var p =
        new Proc(
            null,
            java(
                HOME,
                List.of("-XX:AOTCacheOutput=" + refresh, "-Dspring.context.exit=onRefresh"),
                "-jar",
                jar.toString(),
                "app"))) {
      System.out.println("training with onRefresh ends with exit code " + p.end());
    }
    var zgc = gc("Z");
    var z = train(jar, tmp.resolve("o4.aot"), TRAINING, zgc.toArray(String[]::new));
    System.out.printf("cache trained with ZGC: %.1f MB%n", mb(z.cache()));
    var variants =
        List.of(
            new Variant("ZGC", jar, zgc),
            new Variant("ZGC and cache", jar, cache(z.cache(), STRICT, zgc.get(0), zgc.get(1))),
            new Variant("extracted", jar, List.of()),
            new Variant("Spring AOT", jar, List.of(spring)),
            new Variant("cache, with requests", jar, cache(requests.cache(), STRICT)),
            new Variant("Spring AOT and cache", jar, cache(both.cache(), STRICT, spring)),
            new Variant(
                "cache, no profiles",
                jar,
                cache(
                    requests.cache(),
                    STRICT,
                    "-XX:+UnlockDiagnosticVMOptions",
                    "-XX:-AOTReplayTraining")),
            new Variant("cache, onRefresh", jar, cache(refresh, STRICT)));
    for (var v : variants)
      System.out.printf("   %-21s %s%n", v.name(), prove(v.jar(), v.options()));
    var samples = new LinkedHashMap<String, List<Sample>>();
    for (var v : variants) samples.put(v.name(), new ArrayList<>());
    for (int round = 0; round < ROUNDS; round++) {
      var order = new ArrayList<>(variants);
      Collections.rotate(order, round);
      for (var v : order) samples.get(v.name()).add(measure(v));
    }
    table("process start to ready, ms", samples, Sample::ready);
    table("first request, ms", samples, Sample::first);
    table("first " + REQUESTS + " requests, ms", samples, Sample::all);
    compare("O1", "extracted", "Spring AOT", samples);
    compare("O1", "cache, with requests", "Spring AOT and cache", samples);
    compare("O2", "cache, with requests", "cache, no profiles", samples);
    compare("O4", "ZGC", "ZGC and cache", samples);
    compare("O3", "cache, with requests", "cache, onRefresh", samples);
  }

  // ---- files

  static Path copy(Path from, Path to) throws Exception {
    Files.createDirectories(to);
    try (var files = Files.walk(from)) {
      for (var f : files.toList()) {
        var target = to.resolve(from.relativize(f).toString());
        if (Files.isDirectory(f)) Files.createDirectories(target);
        else Files.copy(f, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    return to;
  }

  static void touch(Path file) throws Exception {
    Files.setLastModifiedTime(
        file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 60_000));
  }

  static Path lib(Path directory, String prefix) throws Exception {
    try (var files = Files.list(directory.resolve("lib"))) {
      return files
          .filter(f -> f.getFileName().toString().matches(prefix + "-[0-9].*"))
          .findFirst()
          .orElseThrow();
    }
  }

  /** Writes the jar again, with the last character of Probe.version() replaced. */
  static void rewrite(Path jar, char digit, boolean more) throws Exception {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipFile(jar.toFile());
        var out = new java.util.zip.ZipOutputStream(bytes)) {
      out.setMethod(ZipEntry.STORED);
      for (var entry : Collections.list(zip.entries())) {
        var content = zip.getInputStream(entry).readAllBytes();
        if (entry.getName().equals("lab/aot/Probe.class")) {
          var text = new String(content, StandardCharsets.ISO_8859_1);
          content =
              text.replaceFirst("version-\\d", "version-" + digit)
                  .getBytes(StandardCharsets.ISO_8859_1);
        }
        var copy = new ZipEntry(entry.getName());
        copy.setTime(entry.getTime());
        copy.setSize(content.length);
        var crc = new java.util.zip.CRC32();
        crc.update(content);
        copy.setCrc(crc.getValue());
        out.putNextEntry(copy);
        out.write(content);
      }
      if (more) {
        out.setMethod(ZipEntry.DEFLATED);
        out.putNextEntry(new ZipEntry("more.txt"));
      }
    }
    Files.write(jar, bytes.toByteArray());
  }

  static Path agentJar(Path file) throws Exception {
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().putValue("Premain-Class", "lab.aot.Agent");
    try (OutputStream out = Files.newOutputStream(file);
        var jar = new JarOutputStream(out, manifest)) {
      for (var name : List.of("lab/aot/Agent.class", "lab/aot/Agent$1.class")) {
        jar.putNextEntry(new ZipEntry(name));
        try (var in = Main.class.getClassLoader().getResourceAsStream(name)) {
          in.transferTo(jar);
        }
      }
    }
    return file;
  }

  static void delete(Path directory) throws Exception {
    try (var files = Files.walk(directory)) {
      for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
    }
  }

  // ---- JDKs

  private static List<Path> jdks;

  /** All JDKs 25 on this machine, this one first. */
  static List<Path> jdks() {
    if (jdks != null) return jdks;
    var found = new ArrayList<>(List.of(HOME));
    try {
      var given = System.getenv("LAB_JDKS");
      if (given != null) Arrays.stream(given.split(":")).map(Path::of).forEach(found::add);
      else if (Files.isExecutable(Path.of("/usr/libexec/java_home")))
        try (var p = new Proc(null, List.of("/usr/libexec/java_home", "-V"))) {
          p.end();
          for (var line : p.output)
            if (line.contains("\" /")) found.add(Path.of(line.substring(line.indexOf("\" /") + 2)));
        }
      else if (Files.isDirectory(Path.of("/usr/lib/jvm")))
        try (var files = Files.list(Path.of("/usr/lib/jvm"))) {
          files.forEach(found::add);
        }
    } catch (Exception e) {
      System.out.println("looking for JDKs: " + e);
    }
    return jdks = found.stream().distinct().filter(h -> version(h).startsWith("25")).toList();
  }

  static String version(Path home) {
    try (var lines = Files.lines(home.resolve("release"))) {
      return lines
          .filter(l -> l.startsWith("JAVA_RUNTIME_VERSION="))
          .map(l -> l.replaceAll(".*=|\"", ""))
          .findFirst()
          .orElse("");
    } catch (Exception e) {
      return "";
    }
  }
}
