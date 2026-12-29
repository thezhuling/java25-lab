package lab.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lab.api.shared.Raw;

/**
 * The parent has no library on its classpath. It compares paths on Boot 2.7.18 (JDK 11) and 4.2.1
 * (JDK 25), the other sections run in one child on 4.2.1. LAB_CHECK=modern/target/modern.jar checks
 * a solution of the exercise instead.
 */
public class ApiDesign {
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path JAVA25 = Path.of(System.getProperty("java.home"), "bin/java");
  static final String[] QUIET = {
    "--server.port=0",
    "--server.address=127.0.0.1",
    "--logging.level.root=OFF",
    "--spring.main.log-startup-info=false"
  };

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    var check = System.getenv("LAB_CHECK");
    if (check != null)
      System.exit(show("lab.api.current.ModernCheck", Path.of(check).toAbsolutePath().toString()));
    try (var old = new App("2.7.18", java11(), "boot27");
        var ant =
            new App(
                "2.7.18 ant",
                java11(),
                "boot27",
                "--spring.mvc.pathmatch.matching-strategy=ant_path_matcher");
        var suffix =
            new App(
                "ant + suffix",
                java11(),
                "boot27",
                "--spring.mvc.pathmatch.matching-strategy=ant_path_matcher",
                "--spring.mvc.pathmatch.use-suffix-pattern=true");
        var now = new App("4.2.1", JAVA25, "boot42")) {
      for (var section : List.of("versions", "placements"))
        if (show("lab.api.current.NewSide", section) != 0) System.exit(1);
      paths(List.of(old, ant, suffix, now));
      for (var section : List.of("slashes", "problems", "query"))
        if (show("lab.api.current.NewSide", section) != 0) System.exit(1);
      System.out.println("\na server that has never heard of QUERY");
      for (var app : List.of(old, now))
        for (var path : List.of("/quotes", "/quotes/1", "/nowhere")) {
          var r = Raw.send(app.port, "QUERY", path, "Content-Type: application/json", "body: {}");
          System.out.printf(
              "P9 %-10s QUERY %-10s %d  Allow: %s%n",
              app.name, path, r.status, r.headers.get("Allow"));
        }
    }
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- required 2: the same requests to the same controller

  static void paths(List<App> apps) throws IOException {
    System.out.println(
        "\n=== 2 (required) the same bytecode on both versions, GET with Accept: application/json");
    for (var app : apps) System.out.println(app.name + ": " + app.versions);
    System.out.printf("%n   %-22s", "");
    for (var app : apps) System.out.printf(" %-28s", app.name);
    System.out.println();
    for (var path :
        List.of(
            "/quotes/1",
            "/quotes/1/",
            "/quotes/1//",
            "/airlines/",
            "/QUOTES/1",
            "/quotes/1.json",
            "/airlines.json",
            "/airports/HKG.json",
            "//quotes/1",
            "/quotes//1",
            "/quotes%2F1",
            "/airports/HK%2FG",
            "/airports/HK%5CG",
            "/%71uotes/1",
            "/quotes/1;v=2",
            "/x/../quotes/1")) {
      var seen = new ArrayList<String>();
      for (var app : apps)
        seen.add(outcome(Raw.send(app.port, "GET", path, "Accept: application/json")));
      System.out.printf(
          "P6 %-22s %-28s %-28s %-28s %-28s %s%n",
          path,
          seen.get(0),
          seen.get(1),
          seen.get(2),
          seen.get(3),
          seen.getFirst().equals(seen.getLast()) ? "" : "<- default differs");
    }
    var seen = new ArrayList<String>();
    for (var app : apps)
      seen.add(
          outcome(
              Raw.send(
                  app.port,
                  "POST",
                  "/quotes/",
                  "Content-Type: text/plain",
                  "Accept: application/json",
                  "body: HKG-TPE")));
    System.out.printf(
        "P6 %-22s %-28s %-28s %-28s %-28s %s%n",
        "POST /quotes/",
        seen.get(0),
        seen.get(1),
        seen.get(2),
        seen.get(3),
        seen.getFirst().equals(seen.getLast()) ? "" : "<- default differs");
  }

  /**
   * Tomcat answers with HTML when it refuses a request itself; the application answers with JSON.
   */
  static String outcome(Raw r) {
    if (r.status == 200) return "200 " + r.body;
    return r.status
        + (r.type().startsWith("text/html")
            ? " from Tomcat"
            : r.type().contains("json") ? " from the app" : " " + r.type());
  }

  // --- children

  static class App implements AutoCloseable {
    final String name, versions;
    final int port;
    final Process process;

    App(String name, Path java, String lib, String... properties) throws IOException {
      this.name = name;
      var args = Stream.concat(Stream.of(QUIET), Stream.of(properties)).toArray(String[]::new);
      process =
          new ProcessBuilder(java(java, lib, "lab.api.shared.PathApp", args))
              .redirectError(ProcessBuilder.Redirect.INHERIT)
              .start();
      var out = new BufferedReader(new InputStreamReader(process.getInputStream()));
      String line;
      while ((line = out.readLine()) != null && !line.startsWith("PORT ")) System.out.println(line);
      if (line == null) throw new IllegalStateException(name + " did not start");
      port = Integer.parseInt(line.split(" ")[1]);
      versions = line.split(" ", 3)[2];
    }

    public void close() {
      process.destroy();
    }
  }

  static int show(String main, String... args) throws Exception {
    var process = new ProcessBuilder(java(JAVA25, "boot42", main, args)).inheritIO().start();
    Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
    return process.waitFor();
  }

  static List<String> java(Path java, String lib, String main, String... args) throws IOException {
    try (var files = Files.list(JAR.resolveSibling("lib").resolve(lib))) {
      var classpath =
          JAR + ":" + files.map(Path::toString).sorted().collect(Collectors.joining(":"));
      var command =
          new ArrayList<>(
              List.of(
                  java.toString(),
                  "-Duser.timezone=Asia/Shanghai",
                  "-Duser.language=en",
                  "-cp",
                  classpath,
                  main));
      command.addAll(List.of(args));
      return command;
    }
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
    var java = home == null ? null : Path.of(home, "bin/java");
    if (java == null || !Files.isExecutable(java))
      throw new IllegalStateException("JDK 11 not found, set JAVA11_HOME");
    return java;
  }
}
