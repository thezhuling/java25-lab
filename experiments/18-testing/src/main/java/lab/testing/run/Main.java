package lab.testing.run;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/**
 * bin/lesson 18-testing; LAB_SMALL=1 for one round of every timing. LAB_PART picks one part:
 * behaviour (P1, P3, P7 to P9, not timed), contexts (P2, P4, P5) or containers (P6).
 */
public class Main {
  static final boolean SMALL = System.getenv("LAB_SMALL") != null;
  static final String APP = "lab.testing.app.";
  static Path tmp;

  /** What one child process reported. */
  record Run(List<String> lines) {
    long number(String key) {
      return Long.parseLong(text(key).split(" ")[0]);
    }

    String text(String key) {
      return lines.stream()
          .filter(l -> l.startsWith(key + " "))
          .findFirst()
          .orElseThrow()
          .substring(key.length() + 1);
    }

    /** Time for the test classes, without the loop that only measures single requests. */
    long ms() {
      return number("ms")
          - (lines.stream().anyMatch(l -> l.startsWith("loop ")) ? number("loop") : 0);
    }

    List<Long> contexts() {
      return Stream.of(text("contexts").split(" ")).map(Long::valueOf).toList();
    }
  }

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    if (check != null) System.exit(ExerciseCheck.run(Path.of(check)) ? 0 : 1);
    tmp = Files.createTempDirectory("lesson18");
    long start = System.nanoTime();
    try {
      versions();
      var part = System.getenv().getOrDefault("LAB_PART", "all");
      if (!List.of("all", "behaviour", "contexts", "containers").contains(part))
        throw new IllegalArgumentException("LAB_PART=" + part);
      if (part.equals("all") || part.equals("behaviour")) behaviour();
      if (part.equals("behaviour")) return;
      child(
          Stream.concat(
                  Stream.of("junit-jupiter"), Stream.of(slices().get("@SpringBootTest, web test")))
              .toArray(String[]::new)); // fills the file cache
      if (!part.equals("containers")) {
        timing(
            "P2 one test class, three clients; ms without the loop of the per request numbers",
            3,
            clients(),
            List.of(new int[] {0, 1}, new int[] {1, 3}, new int[] {2, 3}));
        timing(
            "P4 slice or whole application",
            2,
            slices(),
            List.of(new int[] {0, 1}, new int[] {2, 3}));
        timing(
            "P5 five test classes, how many contexts",
            2,
            cache(),
            List.of(new int[] {0, 1}, new int[] {1, 2}, new int[] {0, 3}, new int[] {0, 4}));
      }
      if (!part.equals("contexts"))
        timing(
            "P6 three test classes on MySQL containers",
            2,
            containers(),
            List.of(new int[] {0, 1}));
    } finally {
      try (var files = Files.walk(tmp)) {
        files.sorted(Collections.reverseOrder()).forEach(p -> p.toFile().delete());
      }
      cleanedUp();
      System.out.printf(
          "load average %.2f, total %.0f s%n",
          ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage(),
          (System.nanoTime() - start) / 1e9);
    }
  }

  static void behaviour() throws Exception {
    migration();
    trap();
    System.out.println("\n== P8, P9 H2 in MySQL mode and MySQL 8.4, the same statements");
    child("databases").lines.forEach(l -> System.out.println("   " + l));
  }

  static void versions() throws Exception {
    try (var in = org.junit.jupiter.api.Test.class.getResourceAsStream("Test.class")) {
      var b = in.readNBytes(8);
      System.out.println(
          "JDK "
              + Runtime.version().feature()
              + ", Boot "
              + org.springframework.boot.SpringBootVersion.getVersion()
              + ", JUnit "
              + org.junit.jupiter.api.Test.class.getPackage().getImplementationVersion()
              + " (class files for Java "
              + (b[7] - 44)
              + ", null-marked by JSpecify: "
              + org.junit.jupiter.api.Test.class
                  .getPackage()
                  .isAnnotationPresent(org.jspecify.annotations.NullMarked.class)
              + ")");
    }
    System.out.printf(
        "load average %.2f%n", ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }

  /** P1, P3 */
  static void migration() throws Exception {
    System.out.println("\n== P1 a test written for Boot 2.7, compiled against 4.2.1");
    var source = tmp.resolve("OldQuoteTest.java");
    try (var in = Main.class.getResourceAsStream("/old/OldQuoteTest.java.txt")) {
      Files.copy(in, source);
    }
    var compiler = ToolProvider.getSystemJavaCompiler();
    var found = new DiagnosticCollector<JavaFileObject>();
    try (var files = compiler.getStandardFileManager(null, null, null)) {
      compiler
          .getTask(
              null,
              files,
              found,
              List.of("-proc:none", "-d", tmp.toString(), "-Xlint:deprecation", "-cp", classPath()),
              null,
              files.getJavaFileObjects(source))
          .call();
    }
    for (var kind : List.of(Diagnostic.Kind.ERROR, Diagnostic.Kind.WARNING)) {
      var messages =
          found.getDiagnostics().stream()
              .filter(d ->
                  d.getKind() == kind
                      || kind == Diagnostic.Kind.WARNING
                          && d.getKind() == Diagnostic.Kind.MANDATORY_WARNING)
              .filter(d ->
                  kind == Diagnostic.Kind.WARNING
                      || d.getCode().equals("compiler.err.doesnt.exist"))
              .map(d ->
                  "line "
                      + d.getLineNumber()
                      + " "
                      + d.getMessage(null).lines().findFirst().orElse(""))
              .distinct()
              .toList();
      System.out.println(
          "   "
              + (kind == Diagnostic.Kind.ERROR ? "missing packages: " : "warnings: ")
              + messages.size());
      messages.forEach(m -> System.out.println("     " + m));
    }

    System.out.println("-- P1 package names corrected, nothing else changed");
    print(
        tests(
            "junit-jupiter",
            "MigrationTests$",
            "MockMvcWithoutAnnotation",
            "TestRestTemplateWithoutAnnotation",
            "RestTestClientWithoutAnnotation",
            "RestTestClientWithAnnotation"));
    System.out.println("-- P1 a JUnit 4 test on the vintage engine");
    print(tests("junit-vintage", "MigrationTests$", "JUnit4Style"));
    System.out.println("-- P3 an exception nobody handles");
    print(tests("junit-jupiter", "MigrationTests$", "BoomMock", "BoomPort"));
  }

  static void print(Run run) {
    run.lines.stream()
        .filter(l -> !l.matches("(ms|beans|contexts|containers) .*"))
        .forEach(l ->
            System.out.println("     " + (l.length() > 230 ? l.substring(0, 230) + "..." : l)));
  }

  static Map<String, String[]> clients() {
    var v = new LinkedHashMap<String, String[]>();
    v.put("mock, MockMvc", of("ClientTests$", "MockWithMockMvc"));
    v.put("mock, RestTestClient", of("ClientTests$", "MockWithRestTestClient"));
    v.put("port, TestRestTemplate", of("ClientTests$", "PortWithTestRestTemplate"));
    v.put("port, RestTestClient", of("ClientTests$", "PortWithRestTestClient"));
    return v;
  }

  static Map<String, String[]> slices() {
    var v = new LinkedHashMap<String, String[]>();
    v.put("@WebMvcTest", of("SliceTests$", "WebSlice"));
    v.put("@SpringBootTest, web test", of("SliceTests$", "WebFull"));
    v.put("@DataJpaTest", of("SliceTests$", "JpaSlice"));
    v.put("@SpringBootTest, JPA test", of("SliceTests$", "JpaFull"));
    return v;
  }

  static Map<String, String[]> cache() {
    var v = new LinkedHashMap<String, String[]>();
    v.put("same configuration", of("CacheTests$Same$", "T1", "T2", "T3", "T4", "T5"));
    v.put("+ the same @MockitoBean", of("CacheTests$SameMock$", "T1", "T2", "T3", "T4", "T5"));
    v.put(
        "+ mock fields named differently",
        of("CacheTests$MockFieldNames$", "T1", "T2", "T3", "T4", "T5"));
    v.put("different property", of("CacheTests$Properties$", "T1", "T2", "T3", "T4", "T5"));
    v.put("@DirtiesContext", of("CacheTests$Dirty$", "T1", "T2", "T3", "T4", "T5"));
    return v;
  }

  static Map<String, String[]> containers() {
    var v = new LinkedHashMap<String, String[]>();
    v.put("a container per class", of("ContainerTests$Own$", "T1", "T2", "T3"));
    v.put("one container, 3 contexts", of("ContainerTests$SharedDb$", "T1", "T2", "T3"));
    return v;
  }

  /**
   * Every variant in a new JVM, as a build tool would run it, so class loading and a cold JIT
   * belong to the result. The order is reversed in every other round.
   */
  static void timing(String title, int rounds, Map<String, String[]> variants, List<int[]> compare)
      throws Exception {
    System.out.println("\n== " + title);
    var names = List.copyOf(variants.keySet());
    var runs = new LinkedHashMap<String, List<Run>>();
    names.forEach(n -> runs.put(n, new ArrayList<>()));
    for (int round = 0; round < (SMALL ? 1 : rounds); round++) {
      var order = new ArrayList<>(names);
      if (round % 2 == 1) Collections.reverse(order);
      for (var name : order) {
        var run =
            child(
                Stream.concat(Stream.of("junit-jupiter"), Stream.of(variants.get(name)))
                    .toArray(String[]::new));
        if (!run.text("tests").endsWith(" 0 failed")) {
          print(run);
          throw new IllegalStateException(name + " failed");
        }
        runs.get(name).add(run);
      }
    }
    for (var name : names) {
      var r = runs.get(name);
      var ms = r.stream().map(Run::ms).toList();
      var contexts = new TreeSet<>(r.stream().map(x -> x.contexts().size()).toList());
      var line =
          new StringBuilder(
              String.format(
                  "   %-32s ms %-20s median %5d  contexts %s, start ms: first %s",
                  name,
                  ms,
                  median(ms),
                  contexts,
                  r.stream().map(x -> x.contexts().getFirst()).toList()));
      var later = r.stream().flatMap(x -> x.contexts().stream().skip(1)).toList();
      if (!later.isEmpty())
        line.append(", later ")
            .append(Collections.min(later))
            .append(" to ")
            .append(Collections.max(later));
      line.append(", beans ").append(r.getFirst().number("beans"));
      if (r.getFirst().number("containers") > 0)
        line.append(", containers ").append(r.stream().map(x -> x.number("containers")).toList());
      if (r.getFirst().lines.stream().anyMatch(l -> l.startsWith("request ")))
        line.append(", us per request ").append(r.stream().map(x -> x.number("request")).toList());
      System.out.println(line);
    }
    for (var pair : compare) compare(names.get(pair[0]), names.get(pair[1]), runs, "ms", "");
    if (title.startsWith("P2"))
      for (var pair : compare)
        compare(names.get(pair[0]), names.get(pair[1]), runs, "request", " us per request");
  }

  static void compare(String a, String b, Map<String, List<Run>> runs, String key, String unit) {
    var x = runs.get(a).stream().map(r -> key.equals("ms") ? r.ms() : r.number(key)).toList();
    var y = runs.get(b).stream().map(r -> key.equals("ms") ? r.ms() : r.number(key)).toList();
    boolean overlap =
        Collections.min(x) <= Collections.max(y) && Collections.min(y) <= Collections.max(x);
    System.out.printf(
        "   -> %s vs %s: %s%n",
        a,
        b,
        x.size() < 2
            ? "one round only, no conclusion" + unit
            : overlap
                ? "no difference, the ranges overlap" + unit
                : String.format(
                    "%d vs %d%s, x%.2f",
                    median(x),
                    median(y),
                    unit.isEmpty() ? " ms" : unit,
                    (double) median(y) / median(x)));
  }

  static long median(List<Long> v) {
    var s = v.stream().sorted().toList();
    return (s.get((s.size() - 1) / 2) + s.get(s.size() / 2)) / 2;
  }

  /** P7 */
  static void trap() throws Exception {
    System.out.println(
        "\n== P7 @Testcontainers and a static @Container in a common base class, two test classes");
    print(tests("junit-jupiter", "ContainerTests$Trap$", "T1", "T2"));
    System.out.println(
        "-- P7 the container as a @Bean with @ServiceConnection, the same two test classes");
    var fixed = tests("junit-jupiter", "ContainerTests$Fixed$", "T1", "T2");
    print(fixed);
    System.out.println(
        "     contexts started: "
            + fixed.contexts().size()
            + ", containers: "
            + fixed.number("containers"));
  }

  static Run tests(String engine, String prefix, String... classes) throws Exception {
    return child(
        Stream.concat(Stream.of(engine), Stream.of(of(prefix, classes))).toArray(String[]::new));
  }

  static String[] of(String prefix, String... classes) {
    return Stream.of(classes).map(c -> APP + prefix + c).toArray(String[]::new);
  }

  static String classPath() throws Exception {
    var jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    try (var lib = Files.list(jar.resolveSibling("lib"))) {
      return Stream.concat(Stream.of(jar), lib.sorted())
          .map(Path::toString)
          .collect(Collectors.joining(File.pathSeparator));
    }
  }

  static Run child(String... args) throws Exception {
    var out = tmp.resolve("out.txt");
    // Testcontainers writes ~/.testcontainers.properties, so the child gets another home directory
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-XX:+EnableDynamicAgentLoading",
                "-Xmx512m",
                "-Duser.timezone=Asia/Shanghai",
                "-Duser.home=" + tmp,
                "-Dlogging.level.root=OFF",
                "-Dspring.main.banner-mode=off",
                "-cp",
                classPath(),
                Child.class.getName()));
    command.addAll(Arrays.asList(args));
    var p =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
    if (!p.waitFor(120, TimeUnit.SECONDS)) p.destroy();
    var lines = Files.readAllLines(out);
    if (p.waitFor() != 0)
      throw new IllegalStateException(
          "child failed: " + String.join(" ", args) + "\n" + String.join("\n", lines));
    if (System.getenv("LAB_VERBOSE") != null) lines.forEach(System.out::println);
    return new Run(
        lines.stream().filter(l -> l.startsWith("@ ")).map(l -> l.substring(2)).toList());
  }

  /**
   * Looks only at containers that carry the label of Testcontainers. Ryuk removes itself about ten
   * seconds after its last client.
   */
  static void cleanedUp() throws Exception {
    var left = List.<String>of();
    for (int i = 0; i < 30; i++) {
      left =
          containers(
              "docker",
              "ps",
              "-a",
              "--filter",
              "label=org.testcontainers=true",
              "--format",
              "{{.Names}} {{.Image}} {{.Status}}");
      if (left.isEmpty()) break;
      Thread.sleep(1000);
    }
    System.out.println(
        "\ncontainers with the label org.testcontainers left on this machine: "
            + (left.isEmpty() ? "none" : left));
  }

  static List<String> containers(String... command) throws Exception {
    var p = new ProcessBuilder(command).redirectErrorStream(true).start();
    var lines = new String(p.getInputStream().readAllBytes()).lines().toList();
    p.waitFor();
    return lines;
  }
}
