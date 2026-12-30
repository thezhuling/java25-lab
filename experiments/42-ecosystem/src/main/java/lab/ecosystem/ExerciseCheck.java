package lab.ecosystem;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/// The two parts of the exercise.
///
/// ```bash
/// LAB_CHECK=experiments/42-ecosystem/exercise/refresh bin/lesson 42-ecosystem
/// LAB_CHECK=experiments/42-ecosystem/exercise/component bin/lesson 42-ecosystem
/// ```
class ExerciseCheck {
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static boolean passed = true;

  static boolean run(String directory) {
    var project = Path.of(directory).toAbsolutePath().normalize();
    try {
      if (!Files.exists(project.resolve("pom.xml")))
        throw new IllegalStateException("no pom.xml in " + directory);
      build(project);
      if (Files.exists(project.resolve("verdict.properties"))) component(project);
      else refresh(project);
    } catch (Exception e) {
      check("the check ran to its end", false, String.valueOf(e.getMessage()));
    }
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE NOT PASSED");
    return passed;
  }

  private static void check(String what, boolean ok, String detail) {
    passed &= ok;
    System.out.println((ok ? "PASS " : "FAIL ") + what + (detail.isEmpty() ? "" : ": " + detail));
  }

  private static void build(Path project) throws Exception {
    var log = Files.createFile(Main.temp("build").resolve("build.txt"));
    var maven =
        new ProcessBuilder("mvn", "-q", "-B", "-f", project + "/pom.xml", "clean", "package")
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    maven.environment().put("JAVA_HOME", System.getProperty("java.home"));
    var process = Child.start(maven);
    if (process.waitFor() != 0)
      throw new IllegalStateException("build failed\n" + tail(Files.readAllLines(log)));
    Child.ALL.remove(process);
  }

  private static String tail(List<String> lines) {
    return Main.clean(
        String.join("\n", lines.subList(Math.max(0, lines.size() - 20), lines.size())));
  }

  // ---- part 1

  private static void refresh(Path project) throws Exception {
    var record = Files.readString(project.resolve("src/main/java/lab/limits/Limits.java"));
    check("Limits is still a record", record.contains("record Limits("), "");
    var port = Docker.freePair();
    System.out.println(
        "Nacos up after " + Nacos.server(port, Map.of("NACOS_AUTH_ENABLE", "false")));
    var address = "127.0.0.1:" + port;
    var http = Docker.freePort();
    var app = (Process) null;
    try (var tool =
        new Child(new Child.Setup("nacos", "NacosTool", Map.of("LAB_NACOS", address))).ready()) {
      put(tool, 10, 10);
      app = start(project, address, http);
      check("starts with the values of Nacos", within(40, http, "10 10"), answer(http));
      put(tool, 20, 20);
      check("a new pair arrives without a restart", within(10, http, "20 20"), answer(http));

      for (var bad : List.of("abc", "0")) {
        tool.ask("put limits.yaml limits:;  max-offers: " + bad + ";  version: 99");
        // long enough to arrive, a good value needs less than a second
        var seen = new TreeSet<String>();
        for (int i = 0; i < 30; i++) {
          seen.add(answer(http));
          Thread.sleep(100);
        }
        check(
            "max-offers " + bad + " published: the old pair stays",
            seen.equals(new TreeSet<>(List.of("200 20 20"))),
            "" + seen);
      }
      put(tool, 30, 30);
      check("the next good pair arrives", within(10, http, "30 30"), answer(http));

      var mixed = new TreeSet<String>();
      var pairs = new TreeSet<String>();
      for (int round = 0; round < 6; round++) {
        put(tool, 40 + round, 40 + round);
        var until = System.nanoTime() + 1_000_000_000L;
        while (System.nanoTime() < until) {
          var parts = answer(http).split(" ");
          if (parts.length == 3 && parts[0].equals("200") && parts[1].equals(parts[2]))
            pairs.add(parts[1]);
          else mixed.add(String.join(" ", parts));
        }
      }
      check(
          "never half of a pair during six changes",
          mixed.isEmpty() && pairs.size() >= 5,
          "pairs " + pairs + ", other answers " + mixed);
      stop(app);

      Docker.stop("nacos");
      app = start(project, address, http);
      var ended = app.waitFor(40, TimeUnit.SECONDS);
      check(
          "Nacos down, no snapshot: refuses to start",
          ended && app.exitValue() != 0,
          ended ? "exit code " + app.exitValue() : "still running, answers " + answer(http));
    } finally {
      if (app != null) stop(app);
      Docker.remove("nacos");
    }
  }

  private static void put(Child tool, int offers, int version) throws Exception {
    var answer =
        tool.ask("put limits.yaml limits:;  max-offers: " + offers + ";  version: " + version);
    if (!answer.equals("true")) throw new IllegalStateException("publishing: " + answer);
  }

  /** Every start has an empty home directory, so there is no snapshot of the configuration. */
  private static Process start(Path project, String nacos, int port) throws IOException {
    var home = Main.temp("home");
    var app =
        new ProcessBuilder(
                java(),
                "-Duser.home=" + home,
                "-jar",
                project.resolve("target/refresh.jar").toString(),
                "--server.port=" + port)
            .redirectErrorStream(true)
            .redirectOutput(Main.logFile("exercise-refresh").toFile());
    app.environment().put("NACOS", nacos);
    return Child.start(app);
  }

  private static void stop(Process process) throws InterruptedException {
    process.destroy();
    if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
    Child.ALL.remove(process);
  }

  private static boolean within(int seconds, int port, String pair) throws InterruptedException {
    return Main.await(seconds, () -> answer(port).equals("200 " + pair)) >= 0;
  }

  private static String answer(int port) {
    try {
      var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/limits"));
      var response = HTTP.send(request.build(), BodyHandlers.ofString());
      return response.statusCode() + (response.statusCode() == 200 ? " " + response.body() : "");
    } catch (IOException e) {
      return e.getClass().getSimpleName();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  // ---- part 2

  private static void component(Path project) throws Exception {
    var verdict = new Properties();
    try (var in = Files.newBufferedReader(project.resolve("verdict.properties"))) {
      verdict.load(in);
    }
    var values = new HashMap<String, String>();
    verdict.stringPropertyNames().forEach(k -> values.put(k, verdict.getProperty(k).strip()));
    var name = values.getOrDefault("component", "");
    var version = values.getOrDefault("version", "");
    var known =
        List.of("nacos", "xxl-job", "redisson", "sentinel", "mapstruct", "springdoc", "clickhouse");
    check(
        "a component this lesson did not test",
        !name.isEmpty() && known.stream().noneMatch(name::contains),
        name.isEmpty() ? "component is empty" : name);
    List<String> jars;
    try (var jar = new java.util.jar.JarFile(project.resolve("target/component.jar").toFile())) {
      jars =
          jar.stream()
              .map(e -> e.getName().replaceAll(".*/", ""))
              .filter(n -> n.endsWith(".jar"))
              .toList();
    }
    check(
        "the version you wrote is the one in the jar",
        jars.contains(name + "-" + version + ".jar"),
        "expected " + name + "-" + version + ".jar");
    check("on Boot 4.2.1", jars.contains("spring-boot-4.2.1.jar"), "");
    check(
        "server is filled in, or none",
        !values.getOrDefault("server", "").isEmpty(),
        values.getOrDefault("server", ""));

    var normal = probe(project, Map.of());
    var broken = probe(project, Map.of("LAB_BREAK", "1"));
    var failed = normal.stream().filter(l -> l.startsWith("CHECK FAILED")).count();
    check("at least two checks", normal.size() >= 2, normal.toString());
    check(
        "the probe notices when the component cannot work (LAB_BREAK=1)",
        broken.stream().filter(l -> l.startsWith("CHECK FAILED")).count() > failed,
        broken.toString());

    var declared =
        switch (values.getOrDefault("declared", "")) {
          case "covers" -> Verdict.Declared.COVERS;
          case "lower" -> Verdict.Declared.LOWER;
          case "none" -> Verdict.Declared.NONE;
          case "not-concerned" -> Verdict.Declared.NOT_CONCERNED;
          default -> null;
        };
    check(
        "stated by the project, with a page",
        declared != null && values.getOrDefault("source", "").startsWith("https://"),
        values.get("declared") + " " + values.get("source"));
    if (declared == null) return;
    var yours = values.getOrDefault("verdict", "");
    if (failed == 0) {
      var expected = Verdict.of(declared, true);
      check(
          "the verdict follows from the rules",
          yours.equals(expected),
          yours + ", by the rules " + expected);
    } else
      check(
          "a check fails: WAIT with a link to the work upstream, or REPLACE",
          yours.equals("REPLACE")
              || yours.equals("WAIT") && values.getOrDefault("upstream", "").startsWith("https://"),
          yours + " " + values.getOrDefault("upstream", ""));
  }

  private static List<String> probe(Path project, Map<String, String> env) throws Exception {
    var log = Main.logFile("exercise-component" + (env.isEmpty() ? "" : "-broken"));
    var builder =
        new ProcessBuilder(
                java(),
                "-Duser.home=" + Main.temp("home"),
                "-jar",
                project.resolve("target/component.jar").toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    builder.environment().remove("LAB_BREAK");
    builder.environment().putAll(env);
    var process = Child.start(builder);
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly().waitFor();
      throw new IllegalStateException("the probe did not end within 2 minutes");
    }
    Child.ALL.remove(process);
    var lines = Files.readAllLines(log);
    if (env.isEmpty() && process.exitValue() != 0)
      throw new IllegalStateException("exit code " + process.exitValue() + "\n" + tail(lines));
    return new ArrayList<>(lines.stream().filter(l -> l.startsWith("CHECK ")).toList());
  }

  private static String java() {
    return Path.of(System.getProperty("java.home"), "bin/java").toString();
  }
}
