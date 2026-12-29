package lab.migrate;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Lesson 24: the same calls from three clients, compared byte by byte; then Spring Cloud on top of
 * HTTP services.
 */
public class Main {
  static final Path TARGET = target();

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    if (check != null) {
      ExerciseCheck.run(Path.of(check).toAbsolutePath());
      return;
    }
    System.out.println("A  Feign, Boot 2.7.18, Spring Cloud 2021.0.9, " + version(java11()));
    System.out.println("B  Feign, Boot 4.2.1, Spring Cloud 2026.0.1, Java " + Runtime.version());
    System.out.println(
        "C  HTTP Service Client, Boot 4.2.1, JDK client; C+ is the corrected translation");
    System.out.println(
        "A' Feign as in A, but sent by feign-httpclient; printed only where it differs from A");
    var cloud = cloud("plain", List.of());
    var retry =
        cloud(
            "spring-retry",
            List.of(
                TARGET.resolve(
                    "cloud/retry/spring-retry-2.0.13.jar"))); // while the comparison runs
    Contract.run(Path.of(System.getenv().getOrDefault("LAB_BASELINE", "")));
    System.out.println("\n-- 2 Spring Cloud on top of HTTP services");
    for (var p : List.of(cloud, retry)) {
      var out = new String(p.getInputStream().readAllBytes());
      if (p.waitFor() != 0) throw new IllegalStateException(out);
      System.out.print(out);
    }
    System.exit(0);
  }

  static Process cloud(String mode, List<Path> extra) throws Exception {
    for (var jar : extra)
      if (!Files.exists(jar)) throw new IllegalStateException(jar + " is missing");
    // with a hosts file the answer for an unknown name does not depend on the DNS of this machine
    var hosts = Files.writeString(TARGET.resolve("hosts-" + mode), "127.0.0.1 localhost\n");
    var command =
        new ArrayList<>(
            List.of(
                java().toString(),
                "-Djdk.net.hosts.file=" + hosts,
                "-Dstdout.encoding=UTF-8",
                "-cp",
                classpath("cloud", extra),
                "lab.migrate.Cloud",
                mode));
    var p = new ProcessBuilder(command).redirectErrorStream(true).start();
    Proc.all.add(p);
    return p;
  }

  static String classpath(String tree, List<Path> extra) {
    var path =
        new StringBuilder(
            TARGET.resolve(tree + "/classes")
                + File.pathSeparator
                + TARGET.resolve(tree + "/lib")
                + "/*");
    extra.forEach(p -> path.append(File.pathSeparator).append(p));
    return path.toString();
  }

  static Path java() {
    return Path.of(System.getProperty("java.home"), "bin/java");
  }

  static Path java11() throws Exception {
    var home = System.getenv("JAVA11_HOME");
    if (home == null || home.isBlank()) {
      if (Files.isExecutable(Path.of("/usr/libexec/java_home")))
        home = output("/usr/libexec/java_home", "-F", "-v", "11");
      else
        try (var d = Files.list(Path.of("/usr/lib/jvm"))) {
          home = d.map(Path::toString).filter(p -> p.contains("11")).findFirst().orElse("");
        }
    }
    var java = Path.of(home.strip(), "bin/java");
    if (!Files.isExecutable(java))
      throw new IllegalStateException("JDK 11 not found, set JAVA11_HOME");
    return java;
  }

  static String version(Path java) throws Exception {
    return output(java.toString(), "--version").lines().findFirst().orElse("?");
  }

  static String output(String... command) throws Exception {
    var p = new ProcessBuilder(command).start();
    var out = new String(p.getInputStream().readAllBytes());
    p.waitFor(20, TimeUnit.SECONDS);
    return out;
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
