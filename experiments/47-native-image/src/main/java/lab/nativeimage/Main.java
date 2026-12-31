package lab.nativeimage;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

/// The service of this repository as a native program: what is missing in it at first, and what it
/// gains and loses against the JVM.
///
/// ```
/// bin/lesson 47-native-image build               builds what is not built yet
/// bin/lesson 47-native-image gaps                three native programs and a JVM, same requests
/// bin/lock bin/lesson 47-native-image compare    JVM, AOT cache, native; needs the lock
/// bin/lesson 47-native-image check               checks the exercise
/// bin/lesson 47-native-image clean               removes the volume with the programs
/// ```
///
/// Needs Docker and the MySQL of `bin/up`. One native build takes 8 to 10 minutes and a container
/// of 6400 MB, so the programs are kept in a volume and built again only if something changed.
public class Main {
  static final String BUILDER =
      "ghcr.io/graalvm/native-image-community@sha256:821333cda14e1f820a6905960f2ff415c6c8ef9fa4ee0978e5b04083bbea0feb";
  static final String RUNTIME =
      "eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c";
  static final String VOLUME = "lesson47-programs", MOCK = "lesson47-mock", APP = "lesson47-app";
  static final String URL =
      "jdbc:mysql://java25-lab-mysql:3306/lesson_47?useSSL=false&allowPublicKeyRetrieval=true";
  static final int ROUNDS = Integer.parseInt(System.getenv().getOrDefault("LAB_ROUNDS", "5"));

  static final int LOAD_ROUNDS = Math.min(3, ROUNDS), WINDOWS = 24, LAST = 4;

  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path HERE = JAR.getParent().getParent(), ROOT = HERE.getParent().getParent();
  static final HttpClient HTTP = HttpClient.newHttpClient();

  /** The name of the service in the volume, which contains a checksum of what is in it. */
  static String service;

  public static void main(String[] args) throws Exception {
    var what = args.length == 0 ? "gaps" : args[0];
    if (what.equals("clean")) {
      Sh.must("volume", "rm", "-f", VOLUME);
      return;
    }
    Runtime.getRuntime().addShutdownHook(new Thread(Main::cleanUp));
    machine();
    prepare(what.equals("check"));
    switch (what) {
      case "build" -> {
        for (var hints : List.of("all", "partial", "none")) program(hints);
      }
      case "gaps" -> gaps();
      case "compare" -> compare();
      case "check" -> System.exit(check() ? 0 : 1);
      default -> throw new IllegalArgumentException(what);
    }
    machine();
  }

  static void cleanUp() {
    try {
      Sh.docker("rm", "-f", APP, MOCK, "lesson47-builder");
      sql("drop database if exists lesson_47");
    } catch (Exception e) {
      System.out.println("could not clean up: " + e);
    }
  }

  static void machine() throws Exception {
    System.out.printf(
        "Docker %s, load average of the host %.2f, running: %s%n",
        Sh.must("info", "-f", "{{.ServerVersion}}, {{.NCPU}} CPUs, {{.MemTotal}} bytes"),
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage(),
        Sh.must("ps", "--format", "{{.Names}}").replace('\n', ' '));
  }

  static void sql(String statement) throws Exception {
    Sh.must("exec", "java25-lab-mysql", "mysql", "-uroot", "-plab", "-e", statement);
  }

  static void emptyTables() throws Exception {
    sql("truncate lesson_47.quote; truncate lesson_47.quote_offer");
  }

  // ---- building

  /** Packages the service with Spring AOT, takes it apart, and copies it into the volume. */
  static void prepare(boolean tests) throws Exception {
    var home = Path.of(System.getProperty("java.home"));
    var maven = new ArrayList<>(List.of("mvn", "-q", "-B", "-Pnative", "clean", "package"));
    if (!tests) maven.add("-DskipTests");
    Sh.run(Map.of("JAVA_HOME", home.toString()), HERE.resolve("service"), maven).orFail("mvn");
    var target = HERE.resolve("service/target");
    var jar = target.resolve("service.jar");
    service = "service-" + checksum(jar);
    Sh.run(
            Map.of(),
            target,
            List.of(
                home.resolve("bin/java").toString(),
                "-Djarmode=tools",
                "-jar",
                "service.jar",
                "extract",
                "--destination",
                "extracted"))
        .orFail("extract");
    var mock = Files.createDirectories(HERE.resolve("target/mock"));
    Sh.run(
            Map.of(),
            ROOT,
            List.of(
                home.resolve("bin/javac").toString(),
                "-d",
                mock.toString(),
                "mock-supplier/MockSupplier.java"))
        .orFail("javac");
    // a jar that is already there stays, because the AOT cache checks its time
    Sh.must(
        "run",
        "--rm",
        "-v",
        VOLUME + ":/p",
        "-v",
        HERE + ":/here:ro",
        RUNTIME,
        "sh",
        "-c",
        "rm -rf /p/mock /p/hints; cp -r /here/target/mock /here/hints /p/; cp /here/target/*.jar /p/mock/;"
            + " [ -d /p/"
            + service
            + " ] || cp -rp /here/service/target/extracted /p/"
            + service);
    sql(
        "drop database if exists lesson_47; create database lesson_47;"
            + " create table lesson_47.quote like quotes_modern.quote;"
            + " create table lesson_47.quote_offer like quotes_modern.quote_offer");
    Sh.docker("rm", "-f", APP, MOCK);
    Sh.must(
        "run",
        "-d",
        "--name",
        MOCK,
        "--network",
        "java25-lab_default",
        "-p",
        "127.0.0.1::" + Load.PORT,
        "-v",
        VOLUME + ":/p:ro",
        RUNTIME,
        "java",
        "-Xmx128m",
        "-cp",
        "/p/mock",
        "MockSupplier");
  }

  /** Of the content, not of the times, so that building the same source again changes nothing. */
  static String checksum(Path jar) throws Exception {
    var sum = new CRC32();
    try (var zip = new ZipFile(jar.toFile())) {
      zip.stream()
          .filter(e -> !e.getName().endsWith("pom.properties"))
          .map(e -> e.getName() + e.getCrc())
          .sorted()
          .forEach(s -> sum.update(s.getBytes()));
    }
    return "%08x".formatted(sum.getValue());
  }

  /// Compiles the jar into a program and returns its path in the volume. The jar is always the
  /// same, only the directory with registrations in front of the libraries changes. `none` has no
  /// such directory. The jar is taken apart first: with the executable jar unpacked as it is and
  /// `.` on the classpath, the loader of Spring Boot gets into the image and the build fails.
  static String program(String hints) throws Exception {
    var sum = new CRC32();
    if (!hints.equals("none"))
      try (var files = Files.walk(HERE.resolve("hints").resolve(hints))) {
        for (var f : files.filter(Files::isRegularFile).sorted().toList())
          sum.update(Files.readAllBytes(f));
      }
    var name = "native-" + hints + "-" + "%08x".formatted(sum.getValue());
    var path = "/p/" + service + "/" + name;
    var there = Sh.docker("run", "--rm", "-v", VOLUME + ":/p", RUNTIME, "cat", path + ".txt");
    if (there.exit() != 0) {
      System.out.println("building " + name + ", 8 to 10 minutes");
      var built =
          Sh.docker(
              "run",
              "--rm",
              "--name",
              "lesson47-builder",
              "-m",
              "6400m",
              "--memory-swap",
              "6400m",
              "-v",
              VOLUME + ":/p",
              "-w",
              "/p/" + service,
              "--entrypoint",
              "bash",
              BUILDER,
              "-c",
              """
              s=$(date +%s)
              native-image -H:Class=lab.modern.ModernApp -o "$1.tmp" -J-Xmx4900m --parallelism=6 \
                -cp "$(ls -d service.jar "../hints/$2" lib/*.jar 2>/dev/null | paste -sd:)" >"$1.log" 2>&1 \
                || { tail -40 "$1.log"; exit 1; }
              mv "$1.tmp" "$1"
              grep -E 'found reachable|registered for reflection|total file size|Peak RSS' "$1.log" >"$1.txt"
              echo "$(( $(date +%s) - s )) s, peak of the container $(cat /sys/fs/cgroup/memory.peak) bytes, file $(stat -c %s "$1") bytes" >>"$1.txt"
              cat "$1.txt"
              """,
              "_",
              name,
              hints);
      there = new Sh.Result(built.exit(), built.output());
    }
    System.out.println(name + "\n  " + there.orFail("native-image").replace("\n", "\n  "));
    return name;
  }

  // ---- running

  static final List<String> JVM =
      List.of("java", "-XX:+UseSerialGC", "-Xmx256m", "-Dspring.aot.enabled=true");
  static final String ZONE = "-Duser.timezone=Asia/Shanghai";

  static List<String> jvm(String... more) {
    var command = new ArrayList<>(JVM);
    command.add(ZONE);
    command.addAll(List.of(more));
    command.addAll(List.of("-jar", "service.jar"));
    return command;
  }

  static List<String> nativeProgram(String name) {
    return List.of("./" + name, "-Xmx256m", ZONE);
  }

  /**
   * Tomcat would close a connection after 100 requests. Starts the service in 1 GB and 2 CPUs. Its
   * first line is the time just before the program.
   */
  static void start(String memory, List<String> command) throws Exception {
    Sh.docker("rm", "-f", APP);
    var args =
        new ArrayList<>(
            List.of(
                "run",
                "-d",
                "--name",
                APP,
                "--network",
                "container:" + MOCK,
                "-m",
                memory,
                "--memory-swap",
                memory,
                "--cpus",
                "2",
                "-e",
                "SPRING_DATASOURCE_URL=" + URL,
                "-e",
                "SERVER_TOMCAT_MAX_KEEP_ALIVE_REQUESTS=-1",
                "-v",
                VOLUME + ":/p",
                "-w",
                "/p/" + service,
                RUNTIME,
                "sh",
                "-c",
                "date +%s%N; exec \"$@\"",
                "_"));
    args.addAll(command);
    Sh.must(args.toArray(String[]::new));
  }

  record Answer(int status, String body) {
    /** What the golden samples ignore. */
    String text() {
      return status + "\n" + body.replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":null");
    }
  }

  static Answer send(String method, String path, String body) throws Exception {
    var port = Sh.must("port", MOCK, Load.PORT + "/tcp").replaceAll(".*:", "");
    var request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build();
    var answer = HTTP.send(request, BodyHandlers.ofString());
    return new Answer(answer.statusCode(), answer.body());
  }

  static void awaitHealth() throws Exception {
    for (int i = 0; i < 300; i++) {
      try {
        if (send("GET", "/actuator/health", null).status() == 200) return;
      } catch (java.io.IOException e) {
        /* not yet */
      }
      Thread.sleep(200);
    }
    throw new IllegalStateException("not up\n" + Sh.docker("logs", "--tail", "30", APP).output());
  }

  static String search(String from) {
    return "{\"from\":\"%s\",\"to\":\"TPE\",\"departDate\":\"2027-03-01\",\"adults\":2}"
        .formatted(from);
  }

  // ---- the gaps

  static void gaps() throws Exception {
    var programs = new LinkedHashMap<String, List<String>>();
    programs.put("JVM with -Dspring.aot.enabled=true", jvm());
    programs.put("native, nothing registered by hand", nativeProgram(program("none")));
    programs.put(
        "native, all charsets, three JSON types and Envelope", nativeProgram(program("partial")));
    programs.put("native, all charsets and all types", nativeProgram(program("all")));
    var debug = "--logging.level.lab.modern=debug";
    for (var p : programs.entrySet()) {
      System.out.println("\n== " + p.getKey());
      emptyTables();
      start("1g", p.getValue());
      awaitHealth();
      System.out.println("health 200");
      describe(send("POST", "/quotes", search("HKG")));
      System.out.println("warnings and errors in the log, default level:");
      reasons();
      var command = new ArrayList<>(p.getValue());
      command.add(debug);
      start("1g", command);
      awaitHealth();
      send("POST", "/quotes", search("HKG"));
      System.out.println("the same at level debug for lab.modern:");
      reasons();
      emptyTables();
      samples();
    }
  }

  static void describe(Answer a) {
    var statuses =
        Pattern.compile("\"name\":\"(\\w+)\",\"status\":\"(\\w+)\"")
            .matcher(a.body())
            .results()
            .map(m -> m.group(1) + " " + m.group(2))
            .collect(Collectors.joining(", "));
    System.out.printf(
        "POST /quotes: %d, suppliers: %s, offers: %d%n", a.status(), statuses, offers(a.body()));
  }

  /** The cheapest offer is in the answer twice. */
  static int offers(String body) {
    return Math.max(0, body.split("\"supplier\":", -1).length - 2);
  }

  /** The lines of the log that say why, without the stack traces. */
  static void reasons() throws Exception {
    Sh.must("logs", APP)
        .lines()
        .filter(l -> l.matches(".*(failed$|Caused by|ERROR|^\\S+(Exception|Error):).*"))
        .distinct()
        .limit(12)
        .forEach(l -> System.out.println("  " + l.substring(0, Math.min(330, l.length()))));
  }

  /** Replays the 14 requests of samples/ and compares with what modern answered on a JVM. */
  static int samples() throws Exception {
    var requests = Files.readString(ROOT.resolve("samples/requests.json"));
    var entry =
        Pattern.compile(
            "\"name\"\\s*:\\s*\"([^\"]+)\",\\s*\"method\"\\s*:\\s*\"(\\w+)\",\\s*\"path\"\\s*:\\s*\"([^\"]+)\"(?:,\\s*\"body\"\\s*:\\s*(\\{[^}]*}))?");
    int same = 0, all = 0;
    for (var m : entry.matcher(requests).results().toList()) {
      var golden =
          Files.readString(ROOT.resolve("samples/golden/modern/" + m.group(1) + ".txt"))
              .stripTrailing();
      var got = send(m.group(2), m.group(3), m.group(4)).text().stripTrailing();
      all++;
      if (got.equals(golden)) same++;
      else
        System.out.println(
            "  differs: "
                + m.group(1)
                + ": "
                + got.replace('\n', ' ').substring(0, Math.min(150, got.length())));
    }
    System.out.printf("samples: %d of %d equal byte for byte%n", same, all);
    if (all != 14) throw new IllegalStateException("found only " + all + " requests");
    return all - same;
  }

  // ---- JVM, AOT cache, native

  record Run(
      double ready,
      double first,
      double thousand,
      double perSecond,
      double cpuMs,
      double cpus,
      double own,
      double rss) {
    @Override
    public String toString() {
      var text =
          "ready %5.0f ms, first %6.1f, 1000 requests %5.0f, own memory %.0f MB, RSS %.0f MB"
              .formatted(ready, first, thousand, own, rss);
      return perSecond == 0
          ? text
          : text + ", %.0f/s, %.2f CPU ms each, %.2f CPUs".formatted(perSecond, cpuMs, cpus);
    }
  }

  static void compare() throws Exception {
    var program = program("all");
    train();
    var groups = new LinkedHashMap<String, List<String>>();
    groups.put("A JVM", jvm());
    groups.put("B JVM + AOT cache", jvm("-XX:AOTCache=app.aot", "-XX:AOTMode=on"));
    groups.put("C native", nativeProgram(program));
    // the JVM gets faster for more than a minute, so the start and the steady load are two parts
    series("start", groups, ROUNDS, 0);
    series("load", groups, LOAD_ROUNDS, WINDOWS);
  }

  static void series(String what, Map<String, List<String>> groups, int rounds, int windows)
      throws Exception {
    System.out.printf("%n== %s, %d rounds, %d s of load%n", what, rounds, windows * 5);
    var runs = new LinkedHashMap<String, List<Run>>();
    for (int round = 1; round <= rounds; round++) {
      var order = new ArrayList<>(groups.keySet());
      Collections.rotate(order, round); // nobody is always the first
      for (var g : order) {
        var r = measure(groups.get(g), windows);
        runs.computeIfAbsent(g, _ -> new ArrayList<>()).add(r);
        System.out.printf("round %d  %-18s %s%n", round, g, r);
      }
    }
    System.out.println("median (lowest to highest)");
    for (var g : groups.keySet()) {
      var r = runs.get(g);
      System.out.printf(
          "%-18s ready %s ms | first %s ms | 1000 requests %s ms | own memory %s MB | RSS %s MB%n",
          g,
          median(r, Run::ready, 0),
          median(r, Run::first, 1),
          median(r, Run::thousand, 0),
          median(r, Run::own, 0),
          median(r, Run::rss, 0));
      if (windows > 0)
        System.out.printf(
            "%-18s last 20 s: %s requests/s | %s CPU ms each | %s CPUs%n",
            "", median(r, Run::perSecond, 0), median(r, Run::cpuMs, 2), median(r, Run::cpus, 2));
    }
  }

  static String median(List<Run> runs, java.util.function.ToDoubleFunction<Run> f, int digits) {
    var v = runs.stream().mapToDouble(f).sorted().toArray();
    var number = "%." + digits + "f";
    return (number + " (" + number + "-" + number + ")")
        .formatted(v[v.length / 2], v[0], v[v.length - 1]);
  }

  /** The two steps of lesson 40, with the same collector and heap as the run. */
  static void train() throws Exception {
    long begin = System.nanoTime();
    start("2g", jvm("-XX:AOTMode=record", "-XX:AOTConfiguration=/tmp/app.aotconf"));
    try (var loader = loader()) {
      loader.say("2000 1 0");
      loader.await("FIRST");
    }
    Sh.must("stop", "-t", "60", APP);
    Sh.must("cp", APP + ":/tmp/app.aotconf", HERE.resolve("target/app.aotconf").toString());
    Sh.must("rm", APP);
    var command = new ArrayList<>(jvm("-XX:AOTMode=create", "-XX:AOTConfiguration=/c/app.aotconf"));
    command.add(command.indexOf("-jar"), "-XX:AOTCache=app.aot");
    var args =
        new ArrayList<>(
            List.of(
                "run",
                "--rm",
                "--name",
                APP,
                "-m",
                "2g",
                "-v",
                VOLUME + ":/p",
                "-v",
                HERE.resolve("target") + ":/c:ro",
                "-w",
                "/p/" + service,
                RUNTIME));
    args.addAll(command);
    Sh.must(args.toArray(String[]::new));
    var size =
        Sh.must(
            "run",
            "--rm",
            "-v",
            VOLUME + ":/p",
            RUNTIME,
            "sh",
            "-c",
            "cd /p/"
                + service
                + "; stat -c %s app.aot; du -cb service.jar lib | tail -1; du -sb /opt/java/openjdk");
    System.out.printf(
        "training: %.1f s; bytes of the cache, of the jars, of the JRE: %s%n",
        (System.nanoTime() - begin) / 1e9, size.replaceAll("\\s+", " "));
  }

  static Sh.Dialog loader() throws Exception {
    var d =
        new Sh.Dialog(
            "docker",
            "exec",
            "-i",
            MOCK,
            "sh",
            "-c",
            "exec java -Xmx128m -cp /p/mock/native-image.jar lab.nativeimage.Load");
    d.await("LOADER");
    return d;
  }

  static Run measure(List<String> command, int windows) throws Exception {
    emptyTables();
    Sh.docker("rm", "-f", APP);
    try (var loader = loader()) {
      loader.say("1000 16 " + windows);
      start("1g", command);
      var first = loader.await("FIRST").split(" ");
      long began = Long.parseLong(Sh.must("logs", APP).lines().findFirst().orElseThrow());
      double rate = 0, used = 0, wall = 1;
      if (windows > 0) {
        var perSecond = new ArrayList<Integer>();
        for (int i = 0; i < windows - LAST; i++)
          perSecond.add(Integer.valueOf(loader.await("WINDOW")));
        long cpu = cpu(), at = System.nanoTime();
        for (int i = 0; i < LAST; i++) perSecond.add(Integer.valueOf(loader.await("WINDOW")));
        used = (cpu() - cpu) / 1e3;
        wall = (System.nanoTime() - at) / 1e6;
        loader.await("DONE");
        System.out.println("  requests/s per window of 5 s: " + perSecond);
        rate =
            perSecond.subList(windows - LAST, windows).stream()
                .mapToInt(Integer::intValue)
                .average()
                .orElseThrow();
      }
      var memory =
          Sh.must(
              "exec",
              APP,
              "sh",
              "-c",
              "grep '^anon ' /sys/fs/cgroup/memory.stat | cut -d' ' -f2; grep VmRSS /proc/1/status | tr -dc 0-9");
      var m = memory.split("\\s+");
      return new Run(
          (Long.parseLong(first[0]) - began) / 1e6,
          Double.parseDouble(first[1]),
          Double.parseDouble(first[2]),
          rate,
          windows == 0 ? 0 : used / (rate * wall / 1e3),
          used / wall,
          Long.parseLong(m[0]) / 1e6,
          Long.parseLong(m[1]) * 1024 / 1e6);
    } finally {
      Sh.docker("rm", "-f", APP);
    }
  }

  /** Microseconds of CPU the container has used. */
  static long cpu() throws Exception {
    return Long.parseLong(
        Sh.must("exec", APP, "head", "-1", "/sys/fs/cgroup/cpu.stat").replaceAll("\\D", ""));
  }

  // ---- the exercise

  static final List<String> NEEDED =
      List.of(
          "SupplierBodies$AlphaBody",
          "SupplierBodies$BetaBody",
          "SupplierBodies$BetaItem",
          "GammaXml$Envelope",
          "GammaXml$Body",
          "GammaXml$Response",
          "GammaXml$Fare");

  static boolean check() throws Exception {
    int failed = 0;
    var reports = HERE.resolve("service/target/surefire-reports");
    long tests = 0;
    if (Files.exists(reports))
      try (var files = Files.list(reports)) {
        for (var f : files.filter(f -> f.toString().endsWith(".xml")).toList())
          tests += Files.readString(f).split("<testcase ", -1).length - 1;
      }
    failed += report("the JVM tests ran and passed, " + tests + " of them", tests > 0);
    var generated =
        Files.readString(
            HERE.resolve(
                "service/target/classes/META-INF/native-image/lab/native-service/reachability-metadata.json"));
    for (var type : NEEDED)
      failed += report("registered: " + type, generated.contains("supplier." + type + "\""));
    boolean charsets = false;
    try (var files = Files.walk(HERE.resolve("service/target/classes/META-INF/native-image"))) {
      for (var f : files.filter(f -> f.endsWith("native-image.properties")).toList())
        charsets |= Files.readString(f).contains("AddAllCharsets");
    }
    failed += report("the jar asks for all charsets", charsets);
    if (failed > 0) {
      System.out.println("not building the native program yet");
      return false;
    }
    start("1g", nativeProgram(program("none")));
    awaitHealth();
    emptyTables();
    var answer = send("POST", "/quotes", search("HKG"));
    describe(answer);
    failed += report("three suppliers OK", answer.body().split("\"OK\"", -1).length == 4);
    emptyTables();
    failed += report("the 14 samples are those of the JVM", samples() == 0);
    System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT PASSED");
    return failed == 0;
  }

  static int report(String what, boolean ok) {
    System.out.println((ok ? "ok    " : "FAIL  ") + what);
    return ok ? 0 : 1;
  }
}
