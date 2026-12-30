package lab.ecosystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

/// Lesson 42: which components work on Boot 4.2.1 and JDK 25. Every component has its own classpath
/// and its own JVMs, this launcher has none of them.
///
/// ```bash
/// bin/lesson 42-ecosystem
/// LAB_ONLY=redisson,springdoc bin/lesson 42-ecosystem
/// ```
public class Main {
  static final Path TARGET = target();
  private static Path temp;

  public static void main(String[] args) throws Exception {
    temp = Files.createTempDirectory("lesson42-");
    Runtime.getRuntime().addShutdownHook(new Thread(Main::cleanUp));
    var check = System.getenv("LAB_CHECK");
    if (check != null) {
      System.exit(ExerciseCheck.run(check) ? 0 : 1);
    }
    System.out.println(
        "Boot 4.2.1, Spring Cloud 2026.0.1, Java "
            + Runtime.version()
            + ". \"control\": the check must notice when something is wrong.");
    // one after the other, they need memory for containers
    var withContainers =
        List.of(
            new Section("nacos", true, Nacos::run),
            new Section("xxl-job", true, XxlJob::run),
            new Section("redisson", true, Components::redisson),
            new Section("clickhouse", true, Components::clickhouse));
    // these run beside them and are printed at the end
    var alone =
        List.of(
            new Section("sentinel", false, Components::sentinel),
            new Section("mapstruct", false, Components::mapstruct),
            new Section("springdoc", false, Components::springdoc));
    var only = System.getenv("LAB_ONLY");
    var wanted = only == null || only.isBlank() ? null : Arrays.asList(only.split(","));
    var known = new ArrayList<Section>(withContainers);
    known.addAll(alone);
    if (wanted != null)
      for (var w : wanted)
        if (known.stream().noneMatch(s -> s.name.equals(w))) {
          System.out.println("LAB_ONLY takes: " + known.stream().map(s -> s.name).toList());
          System.exit(2);
        }
    var done = new ArrayList<Section>();
    try (var executor = Executors.newSingleThreadExecutor()) {
      var background =
          alone.stream()
              .filter(s -> wanted == null || wanted.contains(s.name))
              .map(s -> executor.submit(s::run))
              .toList();
      for (var s : withContainers) if (wanted == null || wanted.contains(s.name)) done.add(s.run());
      for (var f : background) {
        var s = f.get();
        s.flush();
        done.add(s);
      }
    }
    Verdict.print(done);
    System.exit(0);
  }

  private static void cleanUp() {
    Child.closeAll();
    Docker.close();
    XxlJob.dropDatabase();
    try (var files = Files.walk(temp)) {
      for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
    } catch (IOException e) {
      System.err.println("could not delete the temporary directory: " + e.getMessage());
    }
  }

  static Path temp(String name) throws IOException {
    return Files.createTempDirectory(temp, name);
  }

  static Path logFile(String name) throws IOException {
    return Files.createDirectories(TARGET.resolve("logs")).resolve(name + ".log");
  }

  /** Made up on every run, so no password is in the repository. */
  static String secret() {
    var bytes = new byte[48];
    new SecureRandom().nextBytes(bytes);
    return Base64.getEncoder().encodeToString(bytes);
  }

  static double since(long start) {
    return (System.nanoTime() - start) / 1e9;
  }

  /** Seconds until the condition holds, or -1. An exception counts as "not yet". */
  static double await(int seconds, Callable<Boolean> condition) throws InterruptedException {
    var start = System.nanoTime();
    while (since(start) < seconds) {
      try {
        if (condition.call()) return since(start);
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        // try again
      }
      Thread.sleep(250);
    }
    return -1;
  }

  static String clean(String line) {
    return line.replace(TARGET.toString(), "target").replace(temp.toString(), "<temp>");
  }

  static Map<String, String> with(Map<String, String> env, String... more) {
    var all = new java.util.LinkedHashMap<>(env);
    for (int i = 0; i < more.length; i += 2) all.put(more[i], more[i + 1]);
    return all;
  }

  private static Path target() {
    try {
      return Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI())
          .getParent();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
