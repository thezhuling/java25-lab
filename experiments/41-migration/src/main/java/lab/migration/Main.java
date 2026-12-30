package lab.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

/// Takes a copy of `legacy` from Boot 2.7 + JDK 11 to Boot 4.2 + JDK 25, one change per hop. After
/// every step the 14 golden samples are replayed.
///
/// ```
/// bin/lesson 41-migration                       all five hops, then the charset matrix
/// LAB_UNTIL=2 bin/lesson 41-migration           stop after hop 2
/// LAB_DIFF=1 bin/lesson 41-migration            also print every line OpenRewrite changed
/// LAB_CHECK=<directory> bin/lesson 41-migration check the exercise instead
/// LAB_CHECK=<directory> LAB_RECIPE=<recipe> bin/lesson 41-migration
///                                               run one OpenRewrite recipe there first
/// ```
public class Main {
  static final List<String> ZONE =
      List.of("-Duser.timezone=Asia/Shanghai", "-Dsun.jnu.encoding=UTF-8");
  static final String GB = "-Dfile.encoding=GB18030";

  /** How far a version of the service gets. */
  enum Stage {
    COMPILER,
    STARTUP,
    SAMPLES,
    NOTHING_FAILS
  }

  record Total(TreeSet<String> files, int[] lines) {
    Total() {
      this(new TreeSet<>(), new int[2]);
    }

    void add(List<String> changes) {
      for (var c : changes) {
        var part = c.split(" ");
        files.add(part[0]);
        lines[0] += Integer.parseInt(part[1].substring(1));
        lines[1] += Integer.parseInt(part[2].substring(1));
      }
    }

    @Override
    public String toString() {
      return "%d files, +%d -%d".formatted(files.size(), lines[0], lines[1]);
    }
  }

  interface Edit {
    void apply(Project p) throws Exception;
  }

  final Path root;
  final Path schema;
  final Path requests;
  final Path golden;
  final Path jdk11 = Shell.jdk(11);
  final Path jdk17 = Shell.jdk(17);
  final Path jdk25 = Shell.jdk(25);
  final Instant start = Instant.now();
  final List<String> table = new ArrayList<>();

  Service supplier;
  Project p;
  Stage stage;
  List<String> flags = List.of(GB);
  String hop;
  Total tool, manual;

  public static void main(String[] args) throws Exception {
    Shell.temp = Files.createTempDirectory("lesson41");
    var hook = new Thread(Shell::cleanUp);
    Runtime.getRuntime().addShutdownHook(hook);
    var root =
        Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .resolve("../../../..")
            .normalize();
    var check = System.getenv("LAB_CHECK");
    if (check != null) System.exit(Check.run(root, Path.of(check)) ? 0 : 1);
    try {
      new Main(root).run();
    } finally {
      Db.drop();
    }
    System.exit(0);
  }

  Main(Path root) throws Exception {
    this.root = root;
    schema = root.resolve("docker/init/schema.sql");
    requests = root.resolve("samples/requests.json");
    golden = root.resolve("samples/golden/legacy");
  }

  void run() throws Exception {
    int until = Integer.parseInt(System.getenv().getOrDefault("LAB_UNTIL", "5"));
    System.out.printf(
        "JDKs: %s | %s | %s%n",
        Shell.describe(jdk11), Shell.describe(jdk17), Shell.describe(jdk25));
    supplier =
        new Service(
            jdk25,
            List.of(),
            Map.of(),
            List.of(root.resolve("mock-supplier/MockSupplier.java").toString()),
            List.of("{port}"),
            "/health");
    p = new Project(root.resolve("legacy"), "legacy");

    section("control");
    var before = regress("2.7 + 11, untouched", jdk11);
    comparatorCheck();
    if (before != Stage.NOTHING_FAILS) throw new IllegalStateException("the baseline must pass");
    var jars = new ArrayList<Path>();

    hop1();
    jars.add(keep("2.7+17"));
    if (until > 1) {
      hop2();
      jars.add(keep("3.5+17"));
    }
    if (until > 2) {
      hop3();
      jars.add(keep("3.5+25"));
      explicitCharset();
      jars.add(keep("3.5+25 explicit"));
      endHop();
    }
    if (until > 3) hop4();
    if (until > 4) hop5();
    if (until > 2) charsets(jars);
    charsetValues();
    if (until > 0 && System.getenv("LAB_UNTIL") == null) shortcuts();
    section("P9  tool and hand, per hop");
    table.forEach(System.out::println);
    System.out.println("took " + Duration.between(start, Instant.now()).toSeconds() + " s");
  }

  void hop1() throws Exception {
    startHop("P1  hop 1", "2.7 + 11 -> 2.7 + 17");
    without("only java.version = 17", jdk17, p -> p.replaceVersion(Project.JAVA, "17"));
    tool("org.openrewrite.java.migrate.UpgradeToJava17", jdk17, jdk11);
    endHop();
  }

  void hop2() throws Exception {
    startHop("P2 P3  hop 2", "2.7 + 17 -> 3.5 + 17");
    without(
        "only the versions: Boot 3.5.16, Cloud 2025.0.3, MyBatis 3.0.5",
        jdk17,
        p -> {
          p.replaceVersion(Project.BOOT, "3.5.16");
          p.replaceVersion(Project.CLOUD, "2025.0.3");
          p.replaceVersion(Project.MYBATIS, "3.0.5");
        });
    tool("org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_5", jdk17, jdk17);
    manual(
        "Feign settings under their new prefix",
        jdk17,
        p ->
            p.replace(
                "src/main/resources/application.yml",
                "feign.client.config",
                "spring.cloud.openfeign.client.config"));
    manual("accept the trailing slash again", jdk17, Main::trailingSlash);
    endHop();
  }

  static void trailingSlash(Project p) throws Exception {
    var app = "src/main/java/lab/legacy/LegacyApp.java";
    p.replace(
        app,
        "  @Bean(destroyMethod = \"shutdown\")",
        """
          @Bean
          org.springframework.web.filter.UrlHandlerFilter trailingSlash() {
            return org.springframework.web.filter.UrlHandlerFilter.trailingSlashHandler("/quotes/**")
                .wrapRequest()
                .build();
          }

          @Bean(destroyMethod = "shutdown")\
        """);
  }

  void hop3() throws Exception {
    startHop("P4  hop 3", "3.5 + 17 -> 3.5 + 25");
    without("only java.version = 25", jdk25, p -> p.replaceVersion(Project.JAVA, "25"));
    without(
        "java.version = 25 and without the annotationProcessorPaths that hop 1 added",
        jdk25,
        p -> {
          p.replaceVersion(Project.JAVA, "25");
          var pom = p.dir.resolve("pom.xml");
          var text = Files.readString(pom);
          var shorter =
              text.replaceFirst("(?s)<annotationProcessorPaths>.*</annotationProcessorPaths>", "");
          if (shorter.equals(text)) throw new IllegalStateException("nothing to remove");
          Files.writeString(pom, shorter);
        });
    tool("org.openrewrite.java.migrate.UpgradeToJava25", jdk25, jdk17);
  }

  /** The flag is not supported since JDK 18, so the charset goes into the code. */
  void explicitCharset() throws Exception {
    flags = List.of();
    regress("without " + GB, jdk25);
    manual(
        "name the charset in the code",
        jdk25,
        p -> {
          var xml = "src/main/java/lab/legacy/supplier/GammaXml.java";
          p.replace(xml, "xml.getBytes()", "xml.getBytes(GB18030)");
          p.replace(xml, "new String(body)", "new String(body, GB18030)");
          p.replace(
              xml,
              "  private static final String NS = \"urn:gamma\";",
              "  private static final String NS = \"urn:gamma\";\n"
                  + "  private static final java.nio.charset.Charset GB18030 =\n"
                  + "      java.nio.charset.Charset.forName(\"GB18030\");");
        });
  }

  void hop4() throws Exception {
    startHop("P5 P6  hop 4", "3.5 + 25 -> 4.0 + 25");
    without(
        "only the versions: Boot 4.0.11, Cloud 2025.1.6, MyBatis 4.0.1",
        jdk25,
        p -> {
          p.replaceVersion(Project.BOOT, "4.0.11");
          p.replaceVersion(Project.CLOUD, "2025.1.6");
          p.replaceVersion(Project.MYBATIS, "4.0.1");
        });
    tool("org.openrewrite.java.spring.boot4.UpgradeSpringBoot_4_0", jdk25, jdk25);
    manual("MyBatis starter 4.0.1", jdk25, p -> p.replaceVersion(Project.MYBATIS, "4.0.1"));
    var yml = "src/main/resources/application.yml";
    manual(
        "dates end in +00:00 again",
        jdk25,
        p -> append(p, yml, "spring.jackson.datatype.datetime.write-utc-as-offset: true"));
    manual(
        "null for an int is 0 again",
        jdk25,
        p -> append(p, yml, "spring.jackson.deserialization.fail-on-null-for-primitives: false"));
    manual(
        "fields in declaration order again",
        jdk25,
        p -> append(p, yml, "spring.jackson.mapper.sort-properties-alphabetically: false"));
    endHop();
  }

  static void append(Project p, String file, String line) throws Exception {
    var f = p.dir.resolve(file);
    Files.writeString(f, Files.readString(f).stripTrailing() + "\n" + line + "\n");
  }

  void hop5() throws Exception {
    startHop("P7  hop 5", "4.0 + 25 -> 4.2 + 25");
    tool("org.openrewrite.java.spring.boot4.SpringBootProperties_4_1", jdk25, jdk25);
    manual("Boot 4.2.1", jdk25, p -> p.replaceVersion(Project.BOOT, "4.2.1"));
    manual("Spring Cloud 2026.0.1", jdk25, p -> p.replaceVersion(Project.CLOUD, "2026.0.1"));
    manual("MyBatis starter 4.1.0", jdk25, p -> p.replaceVersion(Project.MYBATIS, "4.1.0"));
    endHop();
  }

  /** Why the hops are paired with these JDKs. */
  void shortcuts() throws Exception {
    section("shortcuts that skip a pairing");
    flags = List.of(GB);
    p = new Project(root.resolve("legacy"), "shortcut");
    regress("Boot 2.7, compiled for 11 with JDK 11, run on JDK 25", jdk11, jdk25);
    without("Boot 2.7, java.version = 25", jdk25, p -> p.replaceVersion(Project.JAVA, "25"));
    without(
        "the same with Lombok 1.18.48 and processors switched on",
        jdk25,
        p ->
            p.replace(
                "pom.xml",
                "<java.version>11</java.version>",
                "<java.version>25</java.version><lombok.version>1.18.48</lombok.version>"
                    + "<maven-compiler-plugin.version>3.16.0</maven-compiler-plugin.version>"
                    + "<maven.compiler.proc>full</maven.compiler.proc>"));
    without(
        "Boot 3.5.16, still JDK 11",
        jdk11,
        p -> {
          p.replaceVersion(Project.BOOT, "3.5.16");
          p.replaceVersion(Project.CLOUD, "2025.0.3");
          p.replaceVersion(Project.MYBATIS, "3.0.5");
        });
  }

  void charsets(List<Path> jars) throws Exception {
    section("P8  default charset; the supplier rejects gamma unless we send GB18030");
    System.out.println("zh = LC_ALL=zh_CN.GB18030, otherwise LC_ALL=en_US.UTF-8");
    var rows = new ArrayList<Callable<String>>();
    for (int i = 0; i < jars.size(); i++) {
      var jar = jars.get(i);
      var jdk = i < 2 ? jdk17 : jdk25;
      rows.add(() -> charset(jar, jdk, "en_US.UTF-8", GB));
      rows.add(() -> charset(jar, jdk, "en_US.UTF-8", null));
      rows.add(() -> charset(jar, jdk, "zh_CN.GB18030", null));
      if (i > 1) rows.add(() -> charset(jar, jdk, "zh_CN.GB18030", "-Dfile.encoding=COMPAT"));
      if (i == 2) rows.add(() -> charset(jar, jdk, "en_US.UTF-8", "-Dfile.encoding=COMPAT"));
      if (i == 2) rows.add(() -> charset(jar, jdk, "en_US.UTF-8", "-Dfile.encoding=NO-SUCH"));
    }
    Db.reset(schema);
    try (var pool = Executors.newFixedThreadPool(4)) {
      for (var row : pool.invokeAll(rows)) System.out.println(row.get());
    }
  }

  /** Which values of the flag reach the default charset, without any service. */
  void charsetValues() throws Exception {
    section("P8  the flag alone, on this operating system");
    for (var jdk : List.of(jdk11, jdk17, jdk25)) {
      for (var value : List.of("GB18030", "GBK", "Big5", "NO-SUCH")) {
        var flag = "-Dfile.encoding=" + value;
        System.out.printf(
            "P8  JDK %-18s %-25s %s%n", Shell.describe(jdk), flag, probe(jdk, "en_US.UTF-8", flag));
      }
      System.out.printf(
          "P8  JDK %-18s %-25s %s%n",
          Shell.describe(jdk), "LC_ALL=zh_CN.GBK", probe(jdk, "zh_CN.GBK", null));
    }
    System.out.printf(
        "P8  JDK %-18s %-25s %s%n",
        Shell.describe(jdk25),
        "LC_ALL=zh_CN.GBK COMPAT",
        probe(jdk25, "zh_CN.GBK", "-Dfile.encoding=COMPAT"));
  }

  private String probe(Path jdk, String locale, String flag) throws Exception {
    var source = Files.createTempDirectory(Shell.temp, "probe").resolve("Probe.java");
    Files.writeString(
        source,
        """
        class Probe {
          public static void main(String[] a) {
            System.out.print("file.encoding=" + System.getProperty("file.encoding")
                + " native.encoding=" + System.getProperty("native.encoding")
                + " defaultCharset=" + java.nio.charset.Charset.defaultCharset());
          }
        }
        """);
    var command = new ArrayList<>(List.of(jdk.resolve("bin/java").toString()));
    command.addAll(ZONE);
    if (flag != null) command.add(flag);
    command.add(source.toString());
    return Shell.run(Shell.temp, Map.of("LC_ALL", locale), command.toArray(String[]::new))
        .out()
        .strip();
  }

  private String charset(Path jar, Path jdk, String locale, String flag) throws Exception {
    var jvm = new ArrayList<>(ZONE);
    if (flag != null) jvm.add(flag);
    String gamma;
    try (var s = service(jar, jdk, jvm, Map.of("LC_ALL", locale))) {
      if (!s.up) throw new IllegalStateException(jar + " did not start: " + s.whyNot());
      var first = Samples.JSON.readTree(Files.readString(requests)).get(0);
      var body = Samples.JSON.readTree(Samples.call(s.port, first).body());
      gamma = body.at("/suppliers/2/status").asString();
    }
    return "P8  %-16s %s %-28s gamma %-7s %s"
        .formatted(
            jar.getFileName().toString().replace(".jar", ""),
            locale.startsWith("zh") ? "zh" : "en",
            flag == null ? "no flag" : flag,
            gamma,
            probe(jdk, locale, flag));
  }

  // ---- one hop

  void startHop(String label, String what) {
    hop = what;
    tool = new Total();
    manual = new Total();
    section(label + ": " + what);
  }

  void endHop() throws Exception {
    table.add("P9  %-22s tool: %-22s hand: %-22s -> %s".formatted(hop, tool, manual, p.versions()));
  }

  /** An edit that is thrown away afterwards. */
  void without(String what, Path jdk, Edit edit) throws Exception {
    var saved = stage;
    edit.apply(p);
    regress("no tool, " + what, jdk);
    p.undo();
    stage = saved;
  }

  void tool(String recipe, Path jdk, Path previous) throws Exception {
    var name = recipe.substring(recipe.lastIndexOf('.') + 1);
    var r = p.rewrite(jdk, recipe);
    if (!r.ok()) {
      System.out.println("tool on the JDK of this hop: " + name + " did not run");
      print(Project.errors(r.out()), 3);
      p.undo();
      if (jdk != previous) r = p.rewrite(previous, recipe);
      if (!r.ok()) throw new IllegalStateException(Shell.clean(r.out()));
      System.out.println("tool on the JDK of the hop before: " + name + " ran");
    }
    p.commit(name);
    var changes = p.changes();
    tool.add(changes);
    System.out.println("tool " + name + ": " + (changes.isEmpty() ? "changed nothing" : changes));
    System.out.println("     now " + p.versions());
    if (System.getenv("LAB_DIFF") != null) p.diff().forEach(l -> System.out.println("     " + l));
    regress("tool only", jdk);
  }

  void manual(String what, Path jdk, Edit edit) throws Exception {
    var found = stage;
    edit.apply(p);
    p.commit(what);
    var changes = p.changes();
    manual.add(changes);
    System.out.printf("hand %s: %s, the need for it was shown by: %s%n", what, changes, found);
    regress("after it", jdk);
  }

  Stage regress(String label, Path jdk) throws Exception {
    return regress(label, jdk, jdk);
  }

  Stage regress(String label, Path compiler, Path runtime) throws Exception {
    var built = p.build(compiler);
    if (!built.ok()) {
      System.out.println("  " + label + ": DOES NOT BUILD");
      print(Project.errors(built.out()), 6);
      return stage = Stage.COMPILER;
    }
    Db.reset(schema);
    var jvm = new ArrayList<>(ZONE);
    jvm.addAll(flags);
    try (var s = service(p.jar(), runtime, jvm, Map.of("LC_ALL", "en_US.UTF-8"))) {
      if (!s.up) {
        System.out.println("  " + label + ": compiles, DOES NOT START");
        print(s.whyNot(), 3);
        return stage = Stage.STARTUP;
      }
      var o = Samples.replay(s.port, requests, golden);
      System.out.printf(
          "  %s: compiles, starts, %d of %d samples equal (%d byte for byte)%n",
          label, o.total() - o.differences().size(), o.total(), o.sameBytes());
      printDifferences(o.differences());
      return stage = o.differences().isEmpty() ? Stage.NOTHING_FAILS : Stage.SAMPLES;
    }
  }

  /** Samples that differ at the same paths share a line; the values are those of the first one. */
  private static void printDifferences(Map<String, Map<String, String>> bySample) {
    var groups = new LinkedHashMap<Set<String>, List<String>>();
    bySample.forEach(
        (name, d) -> groups.computeIfAbsent(d.keySet(), _ -> new ArrayList<>()).add(name));
    groups.forEach((paths, names) ->
        System.out.println(
            "     "
                + String.join(", ", names)
                + "  "
                + statusFirst(bySample.get(names.getFirst()))
                + (paths.size() > 2 ? " and " + (paths.size() - 2) + " more paths" : "")));
  }

  private static List<String> statusFirst(Map<String, String> differences) {
    return differences.entrySet().stream()
        .sorted(java.util.Comparator.comparing(e -> !e.getKey().endsWith("status")))
        .limit(2)
        .map(e -> e.getKey() + ": " + e.getValue())
        .toList();
  }

  private Service service(Path jar, Path jdk, List<String> jvm, Map<String, String> env)
      throws Exception {
    return new Service(
        jdk,
        jvm,
        env,
        List.of("-jar", jar.toString()),
        List.of(
            "--server.port={port}",
            "--supplier.url=http://127.0.0.1:" + supplier.port,
            "--spring.datasource.url=" + Db.url()),
        "/actuator/health");
  }

  Path keep(String name) throws Exception {
    return Files.copy(p.jar(), Shell.temp.resolve(name + ".jar"));
  }

  /** A comparison that cannot fail proves nothing. */
  void comparatorCheck() throws Exception {
    var g = Samples.golden(golden.resolve("01-search-ok.txt"));
    var digit = new Samples.Answer(g.status(), g.body().replaceFirst("\\.\\d\\d,", ".999,"));
    var zero = new Samples.Answer(g.status(), g.body().replaceFirst("(\\.\\d\\d),", "$10,"));
    System.out.println(
        "  comparator notices a changed price: "
            + !Samples.diff(g, digit).isEmpty()
            + ", one more trailing zero: "
            + !Samples.diff(g, zero).isEmpty());
  }

  static void print(List<String> lines, int max) {
    lines.stream().limit(max).forEach(l -> System.out.println("     " + l));
    if (lines.size() > max) System.out.println("     ... " + (lines.size() - max) + " more");
  }

  static void section(String title) {
    System.out.printf("%n== %s%n", title);
  }
}
