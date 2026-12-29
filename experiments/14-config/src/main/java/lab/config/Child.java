package lab.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One JVM in a directory of its own. inside() files go to a directory at the front of the
 * classpath, which is what Boot calls "inside the jar", outside() files go to the working
 * directory.
 */
class Child {
  private final Map<String, String> inside = new LinkedHashMap<>(),
      outside = new LinkedHashMap<>(),
      env = new LinkedHashMap<>();
  private final List<String> jvm = new ArrayList<>(), args = new ArrayList<>();
  private final String mode;

  Child(String mode, String... args) {
    this.mode = mode;
    this.args.addAll(List.of(args));
  }

  Child inside(String file, String text) {
    inside.merge(file, text + "\n", String::concat);
    return this;
  }

  Child outside(String file, String text) {
    outside.merge(file, text + "\n", String::concat);
    return this;
  }

  Child env(String name, String value) {
    env.put(name, value);
    return this;
  }

  Child system(String name, String value) {
    jvm.add("-D" + name + "=" + value);
    return this;
  }

  Child arg(String arg) {
    args.add(arg);
    return this;
  }

  record Result(List<String> lines, String log) {
    String first() {
      return lines.isEmpty() ? "nothing\n" + log : lines.getFirst();
    }

    /** The part Boot's failure analyzers print, or null if the application started. */
    List<String> failure() {
      int from = log.indexOf("Description:"), to = log.indexOf("Action:");
      return from < 0
          ? null
          : log.substring(from + 12, to < 0 ? log.length() : to)
              .lines()
              .map(String::strip)
              .filter(l -> !l.isEmpty())
              .toList();
    }
  }

  Result run() throws Exception {
    var dir = Files.createTempDirectory("lesson14");
    try {
      write(dir.resolve("inside"), inside);
      var cwd = write(dir.resolve("cwd"), outside);
      var jar = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
      var command =
          new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString()));
      command.addAll(jvm);
      command.addAll(
          List.of(
              "-cp",
              dir.resolve("inside") + System.getProperty("path.separator") + jar,
              "lab.config.Config",
              mode));
      command.addAll(args);
      var out = dir.resolve("out.txt");
      var builder =
          new ProcessBuilder(command)
              .directory(cwd.toFile())
              .redirectErrorStream(true)
              .redirectOutput(out.toFile());
      builder
          .environment()
          .keySet()
          .removeIf(k -> k.startsWith("DEMO") || k.startsWith("SPRING") || k.startsWith("SHOP"));
      builder.environment().putAll(env);
      var p = builder.start();
      boolean done = p.waitFor(90, TimeUnit.SECONDS);
      if (!done) p.destroyForcibly().waitFor();
      var log = Files.readString(out);
      var result =
          new Result(
              log.lines().filter(l -> l.startsWith("R ")).map(l -> l.substring(2)).toList(), log);
      if (!done || p.exitValue() != 0 && result.failure() == null)
        throw new IllegalStateException(command + "\n" + log);
      return result;
    } finally {
      delete(dir);
    }
  }

  private static Path write(Path dir, Map<String, String> files) throws IOException {
    Files.createDirectories(dir);
    for (var f : files.entrySet()) Files.writeString(dir.resolve(f.getKey()), f.getValue());
    return dir;
  }

  static void delete(Path dir) throws IOException {
    try (var all = Files.walk(dir)) {
      for (var f : all.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
    }
  }
}
