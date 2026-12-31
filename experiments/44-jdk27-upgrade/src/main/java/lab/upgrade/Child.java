package lab.upgrade;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/** Runs the same class files in another JVM, on 25 or on this JDK. */
class Child {
  static final Path NEW = Path.of(System.getProperty("java.home"));
  static final Path OLD = Path.of(System.getenv("JAVA25_HOME"));

  record Result(int exit, List<String> lines) {
    /** What the child has to say, without what the JVM adds. */
    List<String> answers() {
      return lines.stream().filter(l -> l.startsWith("R ")).map(l -> l.substring(2)).toList();
    }

    List<String> containing(String text) {
      return lines.stream().filter(l -> l.contains(text)).toList();
    }
  }

  static Result main(Path jdk, List<String> jvm, Class<?> main, String... args) throws Exception {
    var command = new ArrayList<>(jvm);
    command.addAll(List.of("-cp", classpath(), main.getName()));
    command.addAll(List.of(args));
    return java(jdk, command);
  }

  static Result java(Path jdk, List<String> arguments) throws Exception {
    var command = new ArrayList<>(List.of(jdk.resolve("bin/java").toString()));
    command.addAll(arguments);
    var log = Files.createTempFile("lab-44", ".txt");
    try {
      var process =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor();
        throw new IllegalStateException("no end after 60 s: " + Files.readString(log));
      }
      return new Result(process.exitValue(), Files.readAllLines(log));
    } finally {
      Files.delete(log);
    }
  }

  static String classpath() {
    var jar = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
    return jar + File.pathSeparator + jar.resolveSibling("lib") + "/*";
  }

  static String version(Path jdk) throws IOException {
    var release = new Properties();
    try (var in = Files.newBufferedReader(jdk.resolve("release"))) {
      release.load(in);
    }
    return (release.getProperty("IMPLEMENTOR") + " " + release.getProperty("JAVA_VERSION"))
        .replace("\"", "");
  }

  static void delete(Path directory) throws IOException {
    try (var files = Files.walk(directory)) {
      for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
    }
  }
}
