package lab.queries;

import static lab.queries.Main.TARGET;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import lab.queries.data.Watch;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Compiles each file below samples/ against three versions of the same entity, starts what
 * compiles, then calls it.
 */
class Rename {
  static final Path SAMPLES = TARGET.resolveSibling("samples");
  static final String LIB = jars("lib"), PROCESSOR = jars("processor");
  static final List<String> WITH_PROCESSOR =
      List.of("-processorpath", PROCESSOR + File.pathSeparator + LIB);

  static void run() throws Exception {
    for (var entity : List.of("before", "after", "field-only")) {
      System.out.println(
          "\n"
              + switch (entity) {
                case "before" -> "P1 the entity as it was: field price, getPrice()";
                case "after" ->
                    "P1 field and getter renamed: field amount, getAmount(), the column is still"
                        + " price";
                default -> "P2 only the field renamed: field amount, but still getPrice()";
              });
      for (var use :
          List.of(
              "sort-string",
              "sort-typed",
              "where-string",
              "where-string-not-used",
              "where-metamodel",
              "where-typed",
              "method-name",
              "jpql",
              "native-sql")) System.out.printf("  %-22s %s%n", use, outcome(entity, use));
    }
    System.out.println("\nP3 the metamodel class Fare_, " + Runtime.version());
    var out = Files.createDirectories(TARGET.resolve("work/processor"));
    System.out.println(
        "  processor only on the class path         "
            + text(
                compile(
                    out,
                    "before",
                    "where-metamodel",
                    List.of(),
                    PROCESSOR + File.pathSeparator + LIB)));
    System.out.println(
        "  the same with -proc:full                 "
            + text(
                compile(
                    out,
                    "before",
                    "where-metamodel",
                    List.of("-proc:full"),
                    PROCESSOR + File.pathSeparator + LIB)));
    System.out.println(
        "  processor on -processorpath              "
            + text(compile(out, "before", "where-metamodel", WITH_PROCESSOR, LIB)));
  }

  @SuppressWarnings("unchecked")
  static String outcome(String entity, String use) throws Exception {
    var out = Files.createDirectories(TARGET.resolve("work/" + entity + "/" + use));
    var errors = compile(out, entity, use, WITH_PROCESSOR, LIB);
    if (!errors.isEmpty()) return "COMPILER  " + errors.getFirst();
    var thread = Thread.currentThread();
    var before = thread.getContextClassLoader();
    try (var loader = new URLClassLoader(new URL[] {out.toUri().toURL()}, before)) {
      thread.setContextClassLoader(loader);
      ConfigurableApplicationContext context;
      try {
        context =
            new SpringApplicationBuilder(loader.loadClass("lab.rename.App"))
                .logStartupInfo(false)
                .run(
                    "--spring.datasource.url=jdbc:h2:mem:" + entity + "-" + use,
                    "--logging.level.root=off");
      } catch (Exception e) {
        return "STARTUP   " + root(e);
      }
      try (context) {
        var rows =
            ((Function<ApplicationContext, List<?>>)
                    loader.loadClass("lab.rename.Use").getConstructor().newInstance())
                .apply(context);
        return "works, " + rows.size() + " rows";
      } catch (Exception e) {
        return "FIRST CALL  " + root(e);
      }
    } finally {
      thread.setContextClassLoader(before);
    }
  }

  static String root(Throwable e) {
    while (e.getCause() != null) e = e.getCause();
    return Watch.error(e);
  }

  static String text(List<String> errors) {
    return errors.isEmpty() ? "compiled" : "FAILED " + errors.getFirst();
  }

  static List<String> compile(
      Path out, String entity, String use, List<String> options, String classPath)
      throws Exception {
    try (var old = Files.walk(out)) {
      for (var f : old.filter(Files::isRegularFile).toList()) Files.delete(f);
    }
    var javac = ToolProvider.getSystemJavaCompiler();
    var found = new DiagnosticCollector<JavaFileObject>();
    try (var files = javac.getStandardFileManager(found, null, null)) {
      var all = new ArrayList<>(List.of("-d", out.toString(), "-cp", classPath, "-parameters"));
      all.addAll(options);
      var sources =
          Stream.of(
                  "base/lab/rename/App.java",
                  entity + "/lab/rename/Fare.java",
                  use + "/lab/rename/Use.java")
              .map(SAMPLES::resolve)
              .toList();
      javac
          .getTask(null, files, found, all, null, files.getJavaFileObjectsFromPaths(sources))
          .call();
    }
    return found.getDiagnostics().stream()
        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
        .map(d ->
            "line "
                + d.getLineNumber()
                + ": "
                + d.getMessage(Locale.ENGLISH)
                    .lines()
                    .map(String::strip)
                    .limit(3)
                    .collect(Collectors.joining(" ")))
        .toList();
  }

  static String jars(String dir) {
    return Arrays.stream(TARGET.resolve(dir).toFile().listFiles())
        .map(File::getPath)
        .sorted()
        .collect(Collectors.joining(File.pathSeparator));
  }
}
