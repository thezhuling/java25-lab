package lab.structured;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Compiles the sources under resources/preview at run time and runs them in JVMs of their own, with
 * and without the flag.
 */
class Preview implements AutoCloseable {
  private static final String JAR = System.getProperty("java.class.path");
  private static final Path HERE = Path.of(System.getProperty("java.home"));

  private final Path tmp = Files.createTempDirectory("lesson-09");
  private final Path classes = Files.createDirectory(tmp.resolve("classes"));

  Preview() throws Exception {
    for (var f : List.of("Scopes", "Tiny", "Plain", "Old")) {
      try (var in = Preview.class.getResourceAsStream("/preview/" + f + ".java")) {
        Files.copy(in, source(f));
      }
    }
    var r = javac(HERE, classes, "Scopes", "Tiny", "Plain");
    if (r.exit != 0) throw new IllegalStateException(String.join("\n", r.lines));
  }

  /** Runs one chapter of Scopes, its output goes straight to ours. */
  void scopes(String chapter) throws Exception {
    System.out.flush();
    int exit =
        new ProcessBuilder(
                HERE + "/bin/java",
                "--enable-preview",
                "-cp",
                JAR + File.pathSeparator + classes,
                "lab.structured.Scopes",
                chapter)
            .inheritIO()
            .start()
            .waitFor();
    if (exit != 0) System.out.println("child JVM failed with " + exit);
  }

  void evidence() throws Exception {
    var none = Files.createDirectory(tmp.resolve("none"));
    print("P9 javac Tiny.java, no flag", run(HERE + "/bin/javac", "-d", none, source("Tiny")));
    print("P9 java Tiny, no flag", java(HERE, false, "Tiny"));
    print("P9 java Tiny, --enable-preview", java(HERE, true, "Tiny"));
    print("P9 java Plain, compiled with the flag but uses no preview", java(HERE, false, "Plain"));
    System.out.println(
        "P9 class file versions: Tiny "
            + version(Files.newInputStream(classes.resolve("lab/structured/Tiny.class")))
            + ", Plain (same javac call) "
            + version(Files.newInputStream(classes.resolve("lab/structured/Plain.class")))
            + ", the main class "
            + version(Preview.class.getResourceAsStream("StructuredConcurrency.class")));
    System.out.println("   reflection, no flag at all: " + reflection());

    var jdk21 = find21();
    if (jdk21 == null) System.out.println("P9 no JDK 21 found, set JAVA21_HOME: skipped");
    else {
      var old = Files.createDirectory(tmp.resolve("old"));
      print(
          "P9 the API of 21 to 24: javac on " + name(jdk21),
          run(
              jdk21 + "/bin/javac",
              "--release",
              "21",
              "--enable-preview",
              "-d",
              old,
              source("Old")));
      print(
          "P9    run on 21, --enable-preview",
          run(jdk21 + "/bin/java", "--enable-preview", "-cp", old, "lab.structured.Old"));
      print(
          "P9    the same class on 25, --enable-preview",
          run(HERE + "/bin/java", "--enable-preview", "-cp", old, "lab.structured.Old"));
      print("P9    the same source, javac on 25", javac(HERE, none, "Old"));
      print(
          "P9    the same source, javac on 25 with --release 21",
          run(
              HERE + "/bin/javac",
              "--release",
              "21",
              "--enable-preview",
              "-d",
              none,
              source("Old")));
    }
    var newer = System.getenv("LAB_NEWER_JDK");
    if (newer == null)
      System.out.println("P9 LAB_NEWER_JDK is not set (home of a JDK 26 or later): skipped");
    else {
      var home = Path.of(newer);
      print("P9 compiled by 25, run on " + name(home) + ": Plain", java(home, false, "Plain"));
      print("P9    Tiny, --enable-preview", java(home, true, "Tiny"));
      print("P9    Tiny.java, compiled again there", javac(home, none, "Tiny"));
      print("P9    Scopes.java, compiled again there", javac(home, none, "Scopes"));
    }
  }

  /** JEP 12: the flag is checked for class files, not for calls. */
  private static Object reflection() {
    try {
      var type = Class.forName("java.util.concurrent.StructuredTaskScope");
      try (var scope = (AutoCloseable) type.getMethod("open").invoke(null)) {
        Callable<String> task = () -> "works";
        var subtask = type.getMethod("fork", Callable.class).invoke(scope, task);
        type.getMethod("join").invoke(scope);
        return Class.forName("java.util.concurrent.StructuredTaskScope$Subtask")
            .getMethod("get")
            .invoke(subtask);
      }
    } catch (Exception e) {
      return Search.describe(e);
    }
  }

  // --- processes

  private record Result(int exit, List<String> lines) {}

  private Result java(Path home, boolean flag, String main) throws Exception {
    var cmd = new ArrayList<Object>(List.of(home + "/bin/java"));
    if (flag) cmd.add("--enable-preview");
    cmd.addAll(List.of("-cp", JAR + File.pathSeparator + classes, "lab.structured." + main));
    return run(cmd.toArray());
  }

  private Result javac(Path home, Path out, String... files) throws Exception {
    var cmd =
        new ArrayList<Object>(
            List.of(
                home + "/bin/javac",
                "--release",
                feature(home),
                "--enable-preview",
                "-cp",
                JAR,
                "-d",
                out));
    for (var f : files) cmd.add(source(f));
    return run(cmd.toArray());
  }

  private static Result run(Object... cmd) throws Exception {
    var p =
        new ProcessBuilder(List.of(cmd).stream().map(String::valueOf).toList())
            .redirectErrorStream(true)
            .start();
    List<String> lines;
    try (var r = p.inputReader()) {
      lines = r.readAllLines();
    }
    return new Result(p.waitFor(), lines);
  }

  /**
   * The exit code and the lines that say something, without the path of the temporary directory.
   */
  private void print(String what, Result r) {
    System.out.println(what + " -> exit " + r.exit);
    r.lines.stream()
        .map(l -> l.replace(tmp + "/", "").strip())
        .filter(l ->
            r.exit == 0
                ? !l.startsWith("Note:")
                : l.contains("error:")
                    || l.contains("java.lang.")
                    || l.startsWith("symbol:")
                    || l.startsWith("(use"))
        .forEach(l -> System.out.println("      " + l));
  }

  private Path source(String name) {
    return tmp.resolve(name + ".java");
  }

  private static String version(java.io.InputStream in) throws IOException {
    try (var d = new DataInputStream(in)) {
      d.readInt();
      int minor = d.readUnsignedShort();
      return d.readUnsignedShort() + "." + minor;
    }
  }

  private static String name(Path home) throws IOException {
    return "JDK "
        + Files.readAllLines(home.resolve("release")).stream()
            .filter(l -> l.startsWith("JAVA_VERSION="))
            .findFirst()
            .orElseThrow()
            .replaceAll(".*=|\"", "");
  }

  private static String feature(Path home) throws IOException {
    return name(home).replaceAll("JDK (\\d+).*", "$1");
  }

  private static Path find21() throws Exception {
    var env = System.getenv("JAVA21_HOME");
    if (env != null) return Path.of(env);
    if (!Files.isExecutable(Path.of("/usr/libexec/java_home"))) return null;
    var r = run("/usr/libexec/java_home", "-F", "-v", "21");
    return r.exit == 0 ? Path.of(r.lines.getFirst()) : null;
  }

  @Override
  public void close() throws IOException {
    try (var files = Files.walk(tmp)) {
      files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
    }
  }
}
