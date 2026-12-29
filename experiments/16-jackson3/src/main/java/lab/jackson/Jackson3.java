package lab.jackson;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The parent has no library on its classpath. The old side is a child on JDK 11 with Boot 2.7.18,
 * the new one a child on JDK 25 with 4.2.1. EXERCISE=some/classes/directory checks a solution of
 * the exercise instead.
 */
public class Jackson3 {
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path LIB = JAR.resolveSibling("lib");
  static final String REDIS = "lab16-redis";
  static final Path JAVA25 = Path.of(System.getProperty("java.home"), "bin/java");

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    if (System.getenv("EXERCISE") != null) {
      exercise(Path.of(System.getenv("EXERCISE")).toAbsolutePath());
      return;
    }
    json();
    redis();
    together();
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- required 1: the same classes and the same JSON, four mappers and two compatibility switches

  static final Map<String, String> PREDICTION =
      Map.ofEntries(
          Map.entry("LocalDateTime", "P1"),
          Map.entry("java.util.Date", "P1"),
          Map.entry("empty bean", "P1"),
          Map.entry("unknown field", "P1"),
          Map.entry("enum with toString", "P2"),
          Map.entry("same enum as Map key", "P2"),
          Map.entry("enum by name()", "P2"),
          Map.entry("order of a record", "P3"),
          Map.entry("order, two constructors", "P3"),
          Map.entry("missing int, two constructors", "P3"),
          Map.entry("Lombok getter of iPhone", "P4"),
          Map.entry("{\"iphone\"}", "P4"),
          Map.entry("{\"iPhone\"}", "P4"),
          Map.entry("list without setter", "P4"),
          Map.entry("java.sql.Date", "P5"),
          Map.entry("all-args constructor only", "P5"),
          Map.entry("sha256 of a Quote", "P5"));

  static void json() throws Exception {
    section("1 (required) old and new JSON");
    var lines = new ArrayList<>(old("json"));
    lines.addAll(current("json"));
    for (var v : of(lines, "versions"))
      System.out.printf(
          "Java %s, Boot %s, Jackson %s, Spring Data Redis %s%n",
          v.get(1), v.get(2), v.get(3), v.get(4));
    var byProbe = new LinkedHashMap<String, Map<String, String>>();
    for (var l : of(lines, "json"))
      byProbe.computeIfAbsent(l.get(2), _ -> new LinkedHashMap<>()).put(l.get(1), l.get(3));

    System.out.println(
        "\n"
            + "what changed: injected by Boot, and created with new. The flag is"
            + " spring.jackson.use-jackson2-defaults=true");
    System.out.printf(
        "   %-32s %-9s %-14s %-9s %s%n",
        "", "injected", "flag restores", "new", "builderWithJackson2Defaults restores");
    var same = new ArrayList<String>();
    for (var probe : byProbe.entrySet()) {
      var r = probe.getValue();
      if (!r.containsKey("2.7 injected")) continue;
      boolean injected = !r.get("2.7 injected").equals(r.get("4.2 injected")),
          created = !r.get("2.x new").equals(r.get("3.x new"));
      if (!injected && !created) {
        same.add(probe.getKey());
        continue;
      }
      System.out.printf(
          "%-2s %-32s %-9s %-14s %-9s %s%n",
          PREDICTION.getOrDefault(probe.getKey(), ""),
          probe.getKey(),
          injected ? "CHANGED" : "same",
          restored(injected, r.get("2.7 injected"), r.get("4.2 injected + flag")),
          created ? "CHANGED" : "same",
          restored(created, r.get("2.x new"), r.get("3.x new, 2 defaults")));
    }
    System.out.println("   no change in either: " + String.join(", ", same));

    System.out.println("\nthe values, mappers with the same result in one line");
    for (var probe : byProbe.entrySet()) {
      System.out.printf("%-2s %s%n", PREDICTION.getOrDefault(probe.getKey(), ""), probe.getKey());
      var groups = new LinkedHashMap<String, List<String>>();
      probe
          .getValue()
          .forEach((column, value) -> {
            if (!column.startsWith("fix "))
              groups.computeIfAbsent(value, _ -> new ArrayList<>()).add(column);
          });
      groups.forEach((value, columns) ->
          System.out.printf(
              "     %-62s %s%n", value, groups.size() == 1 ? "all" : String.join(" | ", columns)));
    }

    System.out.println("\none property at a time on 4.2.1, compared with 2.7 injected");
    for (var probe : byProbe.entrySet())
      probe
          .getValue()
          .forEach((column, value) -> {
            if (!column.startsWith("fix ")) return;
            String old = probe.getValue().get("2.7 injected");
            boolean changed = !old.equals(probe.getValue().get("4.2 injected")),
                equal = value.equals(old);
            System.out.printf(
                "%-2s %-32s %-10s spring.jackson.%s%s%n",
                PREDICTION.getOrDefault(probe.getKey(), ""),
                probe.getKey(),
                changed ? (equal ? "back" : "NOT back") : (equal ? "still same" : "BREAKS IT"),
                column.substring(4),
                equal ? "" : "   " + value);
          });
  }

  static String restored(boolean changed, String old, String now) {
    return !changed ? (old.equals(now) ? "-" : "BREAKS IT") : old.equals(now) ? "yes" : "NO";
  }

  // --- required 2: each side reads what the other one wrote

  static void redis() throws Exception {
    section("2 (required) one Redis, each side reads what the other one wrote");
    Thread cleanup = new Thread(Jackson3::removeRedis);
    Runtime.getRuntime().addShutdownHook(cleanup);
    try {
      int port = startRedis();
      var written = new ArrayList<>(old("write", "" + port));
      written.addAll(current("write", "" + port));
      var read = new ArrayList<>(old("read", "" + port));
      read.addAll(current("read", "" + port));

      System.out.println("the same Quote as stored in Redis");
      for (var w : of(written, "written"))
        if (w.get(3).equals("quote") && !w.get(2).equals("jdk"))
          System.out.printf("   %s %-26s %s%n", w.get(1), w.get(2), w.get(4));
      System.out.println("not even written");
      for (var w : of(written, "written"))
        if (w.get(4).startsWith("! "))
          System.out.printf("   %s %-26s %-7s %s%n", w.get(1), w.get(2), w.get(3), w.get(4));

      System.out.println(
          "\n"
              + "ok: equal   TYPE: no error, another class   VALUE: no error, another value   FAIL:"
              + " exception   -: could not be written");
      matrix("control, 2.7 reads its own", read, "old", "old:");
      matrix("control, 4.2 reads its own", read, "new", "new:");
      matrix("2.7 wrote, 4.2 reads", read, "new", "old:");
      matrix("4.2 wrote, 2.7 reads", read, "old", "new:");

      System.out.println("\nthe reasons, writer -> reader");
      for (var r : of(read, "read"))
        if (!r.get(5).equals("ok") && !r.get(5).startsWith("none"))
          System.out.printf(
              "%s %-31s -> %-30s %-7s %s%n",
              prediction(r), r.get(2), r.get(1) + ":" + r.get(3), r.get(4), r.get(5));
    } finally {
      removeRedis();
      Runtime.getRuntime().removeShutdownHook(cleanup);
    }
  }

  static String prediction(List<String> read) {
    return read.get(3).startsWith("generic")
        ? "P6"
        : read.get(3).equals("jdk") ? "P7" : read.get(3).startsWith("snippet") ? "  " : "P8";
  }

  static void matrix(String title, List<List<String>> read, String reader, String writer) {
    var rows = new LinkedHashMap<String, Map<String, String>>();
    for (var r : of(read, "read"))
      if (r.get(1).equals(reader) && r.get(2).startsWith(writer))
        rows.computeIfAbsent(
                prediction(r)
                    + " "
                    + String.format("%-26s -> %-26s", r.get(2).substring(4), r.get(3)),
                _ -> new LinkedHashMap<>())
            .put(r.get(4), cell(r.get(5)));
    System.out.println("\n" + title);
    System.out.printf("   %-56s", "");
    rows.values()
        .iterator()
        .next()
        .keySet()
        .forEach(payload -> System.out.printf(" %-7s", payload));
    System.out.println();
    rows.forEach((name, cells) -> {
      System.out.print(name);
      cells.values().forEach(c -> System.out.printf(" %-7s", c));
      System.out.println();
    });
  }

  static String cell(String result) {
    return result.startsWith("none")
        ? "-"
        : result.equals("ok") ? "ok" : result.split(" ")[0].toUpperCase();
  }

  static int startRedis() throws Exception {
    removeRedis();
    docker(
        "run",
        "-d",
        "--rm",
        "--pull",
        "never",
        "--name",
        REDIS,
        "--memory",
        "128m",
        "-p",
        "127.0.0.1::6379",
        "redis:8.10",
        "--save",
        "",
        "--appendonly",
        "no");
    for (int i = 0; i < 50; i++) {
      if (docker("exec", REDIS, "sh", "-c", "redis-cli ping || true").contains("PONG")) {
        var address = docker("port", REDIS, "6379/tcp").strip();
        return Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
      }
      Thread.sleep(100);
    }
    throw new IllegalStateException("Redis did not start");
  }

  static void removeRedis() {
    try {
      // only ever this name, --rm removes it as well when it stops by itself
      new ProcessBuilder("docker", "rm", "-f", REDIS)
          .redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
          .start()
          .waitFor(20, TimeUnit.SECONDS);
    } catch (IOException | InterruptedException e) {
      System.err.println("remove the container by hand: docker rm -f " + REDIS);
    }
  }

  static String docker(String... args) throws Exception {
    var command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(args));
    return run(command);
  }

  // --- demo

  static void together() throws Exception {
    section("3 Jackson 2 and 3 in one application");
    for (Predicate<String> keep : List.<Predicate<String>>of(NO_MODULE, _ -> true))
      System.out.print(
          run(java(JAVA25, List.of(), jars("boot42", keep), "lab.jackson.current.Together")));
  }

  // --- exercise

  static final String[] OFFERS = {
    "{\"supplier\":\"alpha\",\"flightNo\":\"XA488\",\"carrier\":\"\u793a\u4f8b\u822a\u7a7a\",\"cabin\":\"ECONOMY\",\"price\":1415.80,\"currency\":\"CNY\",\"baggage\":null,"
        + "\"departAt\":\"2027-03-01T08:30:00\",\"validUntil\":\"2027-02-28T16:00:00.000Z\"}",
    "{\"supplier\":\"beta\",\"flightNo\":\"XB730\",\"carrier\":\"Demo Air"
        + " \\\"\u5317\\\"\",\"cabin\":\"BUSINESS\",\"price\":900,\"currency\":\"CNY\",\"baggage\":\"1PC\","
        + "\"departAt\":\"2027-03-01T08:30:15.500\",\"validUntil\":\"2027-02-28T16:00:01.250Z\"}",
    "{\"supplier\":\"gamma\",\"flightNo\":\"XG337\",\"carrier\":\"A/B"
        + " <Air>\",\"cabin\":\"ECONOMY\",\"price\":1E+3,\"currency\":\"CNY\",\"baggage\":null,"
        + "\"departAt\":\"2027-03-01T00:00:00\",\"validUntil\":\"2027-02-28T15:59:59.999Z\"}"
  };

  static void exercise(Path classes) throws Exception {
    if (!Files.isDirectory(classes))
      throw new IllegalArgumentException("not a directory: " + classes);
    section("exercise");
    var expected =
        of(
            old(Stream.concat(Stream.of("sign"), Stream.of(OFFERS)).toArray(String[]::new)),
            "signed");
    var actual =
        of(
            lines(
                run(
                    java(
                        JAVA25,
                        List.of(classes),
                        jars("boot42", NO_MODULE),
                        "lab.jackson.current.SignCheck",
                        OFFERS))),
            "learner");
    boolean ok = actual.size() == 3 * OFFERS.length;
    for (var a : actual) {
      var e = expected.get(Integer.parseInt(a.get(2)));
      boolean text = e.get(1).equals(a.get(3)), sign = e.get(2).equals(a.get(4));
      ok &= text && sign;
      System.out.printf("%s offer %s, %s%n", text && sign ? "PASS" : "FAIL", a.get(2), a.get(1));
      if (!text) System.out.println("     2.7 signs " + e.get(1) + "\n     you sign  " + a.get(3));
      else if (!sign)
        System.out.println(
            "     same text, but sign() returned " + a.get(4) + " instead of " + e.get(2));
    }
    System.out.println(ok ? "EXERCISE PASSED" : "EXERCISE FAILED");
    if (!ok) System.exit(1);
  }

  // --- child JVMs

  static final Predicate<String> NO_MODULE = jar -> !jar.startsWith("spring-boot-jackson2");

  static List<List<String>> old(String... args) throws Exception {
    return lines(
        run(java(java11(), List.of(), jars("boot27", _ -> true), "lab.jackson.old.OldSide", args)));
  }

  static List<List<String>> current(String... args) throws Exception {
    return lines(
        run(
            java(
                JAVA25,
                List.of(),
                jars("boot42", NO_MODULE),
                "lab.jackson.current.NewSide",
                args)));
  }

  static Path java11() throws Exception {
    var home = System.getenv("JAVA11_HOME");
    var finder = Path.of("/usr/libexec/java_home");
    if (home == null && Files.isExecutable(finder)) {
      var p =
          new ProcessBuilder(finder.toString(), "-F", "-v", "11")
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      home = new String(p.getInputStream().readAllBytes()).strip();
    }
    var java = home == null || home.isEmpty() ? null : Path.of(home, "bin/java");
    if (java == null || !Files.isExecutable(java))
      throw new IllegalStateException("JDK 11 not found, set JAVA11_HOME");
    return java;
  }

  static List<Path> jars(String directory, Predicate<String> keep) throws IOException {
    try (var files = Files.list(LIB.resolve(directory))) {
      return files.filter(p -> keep.test(p.getFileName().toString())).sorted().toList();
    }
  }

  static List<String> java(
      Path java, List<Path> directories, List<Path> jars, String main, String... args) {
    var classpath =
        Stream.of(Stream.of(JAR), directories.stream(), jars.stream())
            .flatMap(s -> s)
            .map(Path::toString)
            .collect(Collectors.joining(File.pathSeparator));
    var command =
        new ArrayList<>(
            List.of(java.toString(), "-Duser.timezone=Asia/Shanghai", "-Dfile.encoding=UTF-8"));
    if (java.equals(JAVA25))
      command.addAll(
          List.of(
              "-Dstdout.encoding=UTF-8",
              "--enable-native-access=ALL-UNNAMED",
              "--sun-misc-unsafe-memory-access=allow"));
    command.addAll(List.of("-cp", classpath, main));
    command.addAll(List.of(args));
    return command;
  }

  static String run(List<String> command) throws Exception {
    var out = Files.createTempFile("lesson16", ".log");
    try {
      var process =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(out.toFile())
              .start();
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor();
        throw new IllegalStateException("killed after 60 s: " + command.getLast());
      }
      var text = Files.readString(out);
      if (process.exitValue() != 0)
        throw new IllegalStateException("exit " + process.exitValue() + "\n" + text);
      return text;
    } finally {
      Files.delete(out);
    }
  }

  static List<List<String>> lines(String output) {
    // anything else is a warning worth seeing
    output
        .lines()
        .filter(l -> !l.startsWith("@@"))
        .forEach(l -> System.out.println("     [child] " + l));
    return output
        .lines()
        .filter(l -> l.startsWith("@@"))
        .map(l -> List.of(l.substring(3).split("\t", -1)))
        .toList();
  }

  static List<List<String>> of(List<List<String>> lines, String kind) {
    return lines.stream().filter(l -> l.getFirst().equals(kind)).toList();
  }

  static void section(String title) {
    System.out.println("\n== " + title);
  }
}
