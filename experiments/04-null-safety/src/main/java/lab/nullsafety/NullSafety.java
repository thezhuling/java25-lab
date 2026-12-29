package lab.nullsafety;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compiles the packages under samples/ with and without NullAway, then runs the classes that came
 * out. Every line prints what really happened. Run with bin/lesson 04-null-safety.
 */
public class NullSafety {
  static final Path TARGET =
      Path.of(NullSafety.class.getProtectionDomain().getCodeSource().getLocation().getPath())
          .getParent();
  static final Path SAMPLES = TARGET.resolveSibling("samples");

  /** Error Prone uses javac internals, which are closed since JDK 16 (JEP 396). */
  static final List<String> OPEN_JAVAC =
      Stream.concat(
              Stream.of("api", "file", "main", "model", "parser", "processing", "tree", "util")
                  .map(p ->
                      "-J--add-exports=jdk.compiler/com.sun.tools.javac." + p + "=ALL-UNNAMED"),
              Stream.of("code", "comp")
                  .map(p -> "-J--add-opens=jdk.compiler/com.sun.tools.javac." + p + "=ALL-UNNAMED"))
          .toList();

  static final String NULLAWAY =
      "-Xplugin:ErrorProne -XepDisableAllChecks -Xep:NullAway:ERROR"
          + " -XepOpt:NullAway:OnlyNullMarked=true";

  record Result(int exit, Path classes, List<String> output) {
    long errors() {
      return output.stream().filter(l -> l.contains(": error: ")).count();
    }
  }

  public static void main(String[] args) throws Exception {
    section("1 broken package, the check is off");
    var plain = compile("P1 plain javac", List.of(), "broken", "demo");
    run("P1", plain, "lab.quote.Demo");
    var markedOnly =
        compile("P1 plain javac, @NullMarked added", List.of(), "broken", "marked", "demo");
    run("P1", markedOnly, "lab.quote.Demo");

    section("2 broken package, the check is on");
    compile("P2 NullAway, package not marked", checked(), "broken", "demo");
    compile("P2 NullAway, @NullMarked added", checked(), "broken", "marked", "demo");
    compile(
        "P2 only cheapest() declared @Nullable", checked(), "broken", "marked", "halfway", "demo");
    compile(
        "P3 the same without --add-exports/--add-opens", plugin(""), "broken", "marked", "demo");

    section("3 fixed package, the check is on");
    run("P2", compile("P2 NullAway, fixed", checked(), "fixed", "demo"), "lab.quote.Demo");

    section("4 Spring and Boot");
    run("P4", compile("P4 plain javac", List.of(), "spring"), "lab.client.SpringApis");
    compile("P4 @Nullable return values, no extra settings", checked(), "spring");
    compile("P4 Assert.notNull and own helpers", checked(), "contract");
    compile(
        "P4 the same, CustomContractAnnotations",
        checked("-XepOpt:NullAway:CustomContractAnnotations=org.springframework.lang.Contract"),
        "contract");

    section("5 arrays and type arguments");
    compile("P5 @Nullable on arrays, default mode", checked(), "arrays");
    compile(
        "P5 @Nullable on arrays, JSpecifyMode",
        checked("-XepOpt:NullAway:JSpecifyMode=true"),
        "arrays");
    compile("P5 old Spring @Nullable in List<...>, plain javac", List.of(), "arrays-old");
    run(
        "P6",
        compile("P6 nullable elements, default mode", checked(), "generics"),
        "lab.generics.Elements");
    compile(
        "P6 nullable elements, JSpecifyMode",
        checked("-XepOpt:NullAway:JSpecifyMode=true"),
        "generics");
    compile(
        "P6 nullable elements, plus JSpecifyExperimental",
        checked("-XepOpt:NullAway:JSpecifyMode=true", "-XepOpt:NullAway:JSpecifyExperimental=true"),
        "generics");

    section("6 sub-packages");
    compile("P7 only the parent package is marked", checked(), "subpackage");
    compile(
        "P7 RequireExplicitNullMarking",
        checked("-Xep:RequireExplicitNullMarking:ERROR"),
        "subpackage");

    section("7 Optional");
    run("P8", compile("P8 plain javac", List.of(), "optional"), "lab.optional.Optionals");
    compile("P8 default settings", checked(), "optional");
    compile(
        "P8 CheckOptionalEmptiness",
        checked("-XepOpt:NullAway:CheckOptionalEmptiness=true"),
        "optional");

    section("8 what the check cannot see");
    compile("P9 control: one real mistake added", checked(), "blind", "control");
    run("P9", compile("P9 default mode", checked(), "blind"), "lab.blind.BlindSpots");
    compile("P9 JSpecifyMode", checked("-XepOpt:NullAway:JSpecifyMode=true"), "blind");
  }

  static List<String> checked(String... more) {
    var all = new ArrayList<>(OPEN_JAVAC);
    all.addAll(plugin(more.length == 0 ? "" : " " + String.join(" ", more)));
    return all;
  }

  /** The whole plugin line is one argument. */
  static List<String> plugin(String more) {
    return List.of(
        "-XDcompilePolicy=simple",
        "--should-stop=ifError=FLOW",
        "-processorpath",
        jars("checker") + File.pathSeparator + jars("lib"),
        NULLAWAY + more);
  }

  /** -processorpath does not expand "dir/*" the way -cp does. */
  static String jars(String dir) {
    return Stream.of(TARGET.resolve(dir).toFile().listFiles())
        .map(File::getPath)
        .sorted()
        .collect(Collectors.joining(File.pathSeparator));
  }

  /**
   * Merges the sample directories, a later one replaces files of an earlier one, and starts the
   * JDK's own javac.
   */
  static Result compile(String what, List<String> flags, String... dirs) throws Exception {
    var sources = new TreeMap<String, String>();
    for (var d : dirs) {
      try (var files = Files.walk(SAMPLES.resolve(d))) {
        files
            .filter(f -> f.toString().endsWith(".java"))
            .forEach(f ->
                sources.put(
                    SAMPLES.resolve(d).relativize(f).toString(), SAMPLES.relativize(f).toString()));
      }
    }
    var out = Files.createTempDirectory(Files.createDirectories(TARGET.resolve("work")), "classes");
    var cmd =
        new ArrayList<>(
            List.of(System.getProperty("java.home") + "/bin/javac", "-J-Duser.language=en"));
    cmd.addAll(flags);
    cmd.addAll(
        List.of(
            "--release",
            "25",
            "-parameters",
            "-cp",
            TARGET.resolve("lib") + "/*",
            "-d",
            out.toString()));
    cmd.addAll(sources.values());
    var p = new ProcessBuilder(cmd).directory(SAMPLES.toFile()).redirectErrorStream(true).start();
    var result = new Result(0, out, p.inputReader().lines().toList());
    result = new Result(p.waitFor(), out, result.output);
    System.out.printf(
        "%n%-52s -> %s, %d errors%n",
        what, result.exit == 0 ? "compiled" : "FAILED", result.errors());
    for (int i = 0; i < result.output.size(); i++) {
      var line = result.output.get(i);
      if (line.contains(": error: "))
        System.out.println("     " + line + "\n         " + result.output.get(i + 1).strip());
    }
    if (result.exit != 0 && result.errors() == 0)
      result.output.stream()
          .filter(l -> !l.isBlank())
          .limit(4)
          .forEach(l -> System.out.println("     " + l));
    return result;
  }

  @SuppressWarnings("unchecked")
  static void run(String p, Result r, String demo) throws Exception {
    if (r.exit != 0) {
      System.out.println(p + " nothing to run");
      return;
    }
    var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/empty",
        x -> {
          x.sendResponseHeaders(204, -1);
          x.close();
        });
    server.start();
    try (var loader = new URLClassLoader(new URL[] {r.classes.toUri().toURL()})) {
      var type = loader.loadClass(demo);
      var calls =
          demo.endsWith("SpringApis")
              ? type.getMethod("calls", String.class)
                  .invoke(null, "http://localhost:" + server.getAddress().getPort())
              : type.getMethod("calls").invoke(null);
      ((Map<String, Callable<Object>>) calls).forEach((what, c) -> show(p + "   run: " + what, c));
    } finally {
      server.stop(0);
    }
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }

  static void show(String what, Callable<?> c) {
    String out;
    try {
      out = String.valueOf(c.call());
    } catch (Throwable t) {
      var root = t;
      while (root.getCause() != null) root = root.getCause();
      out =
          "ERROR "
              + root.getClass().getSimpleName()
              + ": "
              + String.valueOf(root.getMessage()).lines().findFirst().orElse("");
    }
    System.out.printf("%-62s -> %s%n", what, out);
  }
}
