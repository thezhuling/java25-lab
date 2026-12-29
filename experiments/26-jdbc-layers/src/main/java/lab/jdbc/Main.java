package lab.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Lesson 26: the four layers of JDBC. No timing. Part 1 reads class files. Part 2 needs the MySQL
 * of bin/up; it creates the database lesson_26 and drops it. LAB_CHECK=modern/target/modern.jar
 * checks the exercise instead.
 */
public class Main {
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final List<String> DRIVERS = List.of("8.0.33", "8.4.0", "9.0.0", "26.10.0");

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    if (check != null && !check.isBlank())
      System.exit(
          child(
                  "26.10.0",
                  "lab.jdbc.child.ModernCheck",
                  false,
                  Path.of(check).toAbsolutePath().toString())
              .status);

    System.out.println("=== 1. The specification stayed, the implementation changed");
    Specification.compare(java11Home());
    Locks.count();

    System.out.println("\n=== 2. One query through four layers, and the way back to the pool");
    var old = child("8.0.33", "lab.jdbc.child.QueryPath", true);
    var current = child("26.10.0", "lab.jdbc.child.QueryPath", true);
    if (old.status != 0 || current.status != 0)
      throw new IllegalStateException(
          "child failed\n" + String.join("\n", old.out) + "\n" + String.join("\n", current.out));
    current.out.forEach(System.out::println);
    compareStacks(old.out, current.out);
    System.exit(child("26.10.0", "lab.jdbc.child.Connections", false).status);
  }

  /** P5: the same frames per layer, without line numbers. */
  static void compareStacks(List<String> old, List<String> current) {
    System.out.println("\n--- the same program with driver 8.0.33");
    for (var side : List.of("write", "read"))
      for (var layer : List.of("spring", "pool", "driver")) {
        List<String> a = frames(old, side, layer), b = frames(current, side, layer);
        System.out.println(
            "P5  "
                + side
                + " "
                + layer
                + ": "
                + (a.equals(b)
                    ? "the same " + a.size() + " frames"
                    : a.size() + " frames with 8.0.33, " + b.size() + " with 26.10.0"));
        if (a.equals(b)) continue;
        var gone = new ArrayList<>(a);
        b.forEach(gone::remove);
        var added = new ArrayList<>(b);
        a.forEach(added::remove);
        gone.forEach(f -> System.out.println("      only 8.0.33   " + f));
        added.forEach(f -> System.out.println("      only 26.10.0  " + f));
        if (gone.isEmpty() && added.isEmpty())
          System.out.println("      the same frames in another order");
      }
  }

  static List<String> frames(List<String> out, String side, String layer) {
    var prefix = "    " + side + " " + layer + " ";
    return out.stream()
        .filter(l -> l.startsWith(prefix))
        .map(l -> l.substring(prefix.length()).strip().replaceFirst(":-?\\d+$", ""))
        .toList();
  }

  record Result(int status, List<String> out) {}

  static Result child(String driver, String main, boolean capture, String... args)
      throws Exception {
    List<Path> lib;
    try (var files = Files.list(JAR.resolveSibling("lib"))) {
      lib = files.sorted().toList();
    }
    var classpath =
        JAR
            + ":"
            + jar("driver-" + driver)
            + ":"
            + lib.stream().map(Path::toString).collect(Collectors.joining(":"));
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp",
                classpath,
                main));
    command.addAll(List.of(args));
    var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
    if (!capture) builder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
    var process = builder.start();
    Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
    var out =
        capture
            ? new String(process.getInputStream().readAllBytes()).lines().toList()
            : List.<String>of();
    return new Result(process.waitFor(), out);
  }

  static Path jar(String name) {
    return JAR.resolveSibling("jars").resolve(name + ".jar");
  }

  static Path java11Home() throws IOException {
    var home = System.getenv("JAVA11_HOME");
    var finder = Path.of("/usr/libexec/java_home");
    if (home == null && Files.isExecutable(finder)) {
      var p =
          new ProcessBuilder(finder.toString(), "-F", "-v", "11")
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      home = new String(p.getInputStream().readAllBytes()).strip();
    }
    if (home == null || !Files.isExecutable(Path.of(home, "bin/java")))
      throw new IllegalStateException("JDK 11 not found, set JAVA11_HOME");
    return Path.of(home);
  }
}
