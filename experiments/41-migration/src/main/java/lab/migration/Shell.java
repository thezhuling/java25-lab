package lab.migration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Child processes, the JDK lookup and temporary files. Nothing here prints a path of this machine.
 */
class Shell {
  static final List<Process> CHILDREN = new CopyOnWriteArrayList<>();
  static Path temp;

  record Result(int exit, String out) {
    boolean ok() {
      return exit == 0;
    }
  }

  static Result run(Path dir, Map<String, String> env, String... command) throws Exception {
    var log = Files.createTempFile(temp, "run", ".txt");
    var p = start(dir, env, log, command);
    if (!p.waitFor(10, TimeUnit.MINUTES)) {
      p.destroyForcibly();
      throw new IllegalStateException("no end after 10 minutes: " + command[0]);
    }
    CHILDREN.remove(p);
    var out = Files.readString(log);
    Files.delete(log);
    return new Result(p.exitValue(), out);
  }

  static Process start(Path dir, Map<String, String> env, Path log, String... command)
      throws IOException {
    var b = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true);
    b.redirectOutput(log.toFile());
    b.environment().putAll(env);
    var p = b.start();
    CHILDREN.add(p);
    return p;
  }

  /** The JDK of one hop, for the architecture this machine really has. */
  static Path jdk(int version) throws Exception {
    var found = System.getenv("JAVA" + version + "_HOME");
    if (found == null && Runtime.version().feature() == version)
      found = System.getProperty("java.home");
    var finder = Path.of("/usr/libexec/java_home");
    if (found == null && Files.isExecutable(finder)) {
      var arch = System.getProperty("os.arch").equals("aarch64") ? "arm64" : "x86_64";
      var r = run(temp, Map.of(), finder.toString(), "-F", "-v", "" + version, "-a", arch);
      if (r.ok()) found = r.out.strip();
    }
    if (found == null || !Files.isExecutable(Path.of(found, "bin/javac")))
      throw new IllegalStateException(
          "JDK " + version + " not found, set JAVA" + version + "_HOME");
    return Path.of(found);
  }

  static String describe(Path jdk) throws IOException {
    var release = Files.readString(jdk.resolve("release"));
    return field(release, "JAVA_VERSION") + " " + field(release, "OS_ARCH");
  }

  private static String field(String release, String key) {
    return release
        .lines()
        .filter(l -> l.startsWith(key + "="))
        .map(l -> l.substring(key.length() + 1).replace("\"", ""))
        .findFirst()
        .orElse("?");
  }

  static String clean(String line) throws IOException {
    return line.replace(temp.toRealPath().toString(), "")
        .replace(temp.toString(), "")
        .replace(System.getProperty("user.home"), "~");
  }

  static void copy(Path from, Path to) throws IOException {
    try (var files = Files.walk(from)) {
      for (var f : (Iterable<Path>) files::iterator) {
        var name = from.relativize(f);
        if (name.startsWith("target") || name.startsWith(".git")) continue;
        var target = to.resolve(name.toString());
        if (Files.isDirectory(f)) Files.createDirectories(target);
        else Files.copy(f, target);
      }
    }
  }

  static void cleanUp() {
    for (var p : List.copyOf(CHILDREN)) p.destroyForcibly();
    try (var files = Files.walk(temp)) {
      for (var f : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(f);
    } catch (IOException e) {
      System.err.println("could not delete the temporary directory: " + e);
    }
  }
}
