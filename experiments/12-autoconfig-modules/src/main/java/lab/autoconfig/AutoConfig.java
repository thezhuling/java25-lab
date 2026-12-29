package lab.autoconfig;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Every row is a fresh JVM running App. Two rows of a pair differ in one jar, one registration file
 * or one property. EXERCISE=some/classes/directory checks a solution of the exercise instead.
 */
public class AutoConfig {
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path TARGET = JAR.getParent();
  static final String OLD =
      "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration";
  static final String NEW =
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration";
  static final Predicate<String> ALL = jar -> true;
  static final Predicate<String> NO_FLYWAY_MODULE =
      jar -> !jar.startsWith("spring-boot-flyway") && !jar.startsWith("spring-boot-starter-flyway");

  public static void main(String[] args) throws Exception {
    long t0 = System.nanoTime();
    if (System.getenv("EXERCISE") != null) {
      exercise(Path.of(System.getenv("EXERCISE")).toAbsolutePath());
      return;
    }
    connectionFetch();
    ownStarter();
    missingModule();
    otherFactoriesKeys();
    excludeOldName();
    orderByOldName();
    classic();
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- required 1: from a property to the code that acts on it

  static void connectionFetch() throws Exception {
    section(
        "1 (required) spring.datasource.connection-fetch on 4.2.1, connections borrowed inside a"
            + " transaction");
    String[] keys = {"dataSource", "hikariBeans", "activeBeforeSql", "activeAfterSql"};
    row("P8", "not set", boot42(ALL).run("-"), keys);
    for (var value : List.of("eager", "lazy", "LAZY", "lasy"))
      row("P8", value, boot42(ALL).run("-", "--spring.datasource.connection-fetch=" + value), keys);
    row(
        "P8",
        "lazy, own DataSource bean",
        boot42(ALL).run("OwnDataSource", "--spring.datasource.connection-fetch=lazy"),
        keys);
    row("P8", "eager, inject HikariDataSource", boot42(ALL).run("NeedsHikari"), "dataSource");
    failure(
        "P8",
        "lazy, inject HikariDataSource",
        boot42(ALL).run("NeedsHikari", "--spring.datasource.connection-fetch=lazy"));

    System.out.println("\nwhat --debug says about the class that reads the property");
    for (var value : List.of("lazy", "lasy"))
      excerpt(
          "P8 " + value,
          boot42(ALL).run("-", "--debug", "--spring.datasource.connection-fetch=" + value),
          "LazyConnectionDataSourceConfiguration");
    excerpt(
        "P8 lazy, own bean",
        boot42(ALL).run("OwnDataSource", "--debug", "--spring.datasource.connection-fetch=lazy"),
        "DataSourceAutoConfiguration.PooledDataSourceConfiguration");
  }

  // --- required 2: a starter of our own, same class files, only the registration differs

  static void ownStarter() throws Exception {
    section("2 (required) one starter, three ways to register it");
    for (var how : List.of("factories", "imports", "both")) {
      row("P4", "2.7.18 " + how, boot27().with(how).run("-"), "clocks", "clockConfigs");
      row("P4", "4.2.1  " + how, boot42(ALL).with(how).run("-"), "clocks", "clockConfigs");
    }
  }

  // --- demos

  static void missingModule() throws Exception {
    section("3 flyway-core on the classpath, with and without spring-boot-flyway");
    String[] keys = {"flyway", "table", "reportMentionsFlyway"};
    Result old = boot27().run("-"), current = boot42(ALL).run("-");
    row("P1", "2.7.18", old, keys);
    row("P1", "4.2.1 without the module", boot42(NO_FLYWAY_MODULE).run("-"), keys);
    row("P1", "4.2.1 with the module", current, keys);
    failure("P2", "without the module, inject Flyway", boot42(NO_FLYWAY_MODULE).run("NeedsFlyway"));
    failure(
        "P2",
        "with it, spring.flyway.enabled=false",
        boot42(ALL).run("NeedsFlyway", "--spring.flyway.enabled=false"));
    excerpt(
        "P2 the same with --debug",
        boot42(ALL).run("NeedsFlyway", "--spring.flyway.enabled=false", "--debug"),
        "FlywayAutoConfiguration");
    failure(
        "P2",
        "2.7.18 Flyway disabled",
        boot27().run("NeedsFlyway", "--spring.flyway.enabled=false"));
    // here the @Bean method sits directly in the excluded class, the easiest case for a hint
    var withoutClock = "--spring.autoconfigure.exclude=lab.starter.ClockAutoConfiguration";
    failure(
        "P2",
        "2.7.18 own starter excluded",
        boot27().with("imports").run("NeedsClock", withoutClock));
    failure(
        "P2",
        "4.2.1  own starter excluded",
        boot42(ALL).with("imports").run("NeedsClock", withoutClock));
    row("P3", "2.7.18", old, "files", "candidates", "active");
    row("P3", "4.2.1", current, "files", "candidates", "active");
  }

  static void otherFactoriesKeys() throws Exception {
    section("4 other keys of spring.factories on 4.2.1");
    row(
        "P5",
        "ApplicationListener",
        boot42(ALL).with("listener-in-factories").run("-"),
        "listener");
    row(
        "P5",
        "EnvironmentPostProcessor, old key",
        boot42(ALL).with("epp-old-key").run("-"),
        "lab.default");
    row(
        "P5",
        "EnvironmentPostProcessor, new key",
        boot42(ALL).with("epp-new-key").run("-"),
        "lab.default");
  }

  static void excludeOldName() throws Exception {
    section("5 spring.autoconfigure.exclude after the packages moved");
    String[] keys = {"dataSource", "exclusions"};
    row("P6", "2.7.18 old name", boot27().run("-", "--spring.autoconfigure.exclude=" + OLD), keys);
    row(
        "P6",
        "4.2.1  old name",
        boot42(ALL).run("-", "--spring.autoconfigure.exclude=" + OLD),
        keys);
    row(
        "P6",
        "4.2.1  new name",
        boot42(ALL).run("-", "--spring.autoconfigure.exclude=" + NEW),
        keys);
    failure(
        "P6",
        "4.2.1  not an auto-configuration",
        boot42(ALL).run("-", "--spring.autoconfigure.exclude=lab.autoconfig.App"));
    row(
        "P7",
        "4.2.1  old name + replacements",
        boot42(ALL).with("replacements").run("-", "--spring.autoconfigure.exclude=" + OLD),
        keys);
  }

  static void orderByOldName() throws Exception {
    section("6 @ConditionalOnBean(DataSource) with afterName = the old or the new class name");
    String[] keys = {"afterOldName", "afterNewName", "dataSource"};
    for (var name : List.of("after-old-name", "after-new-name")) {
      row("P7", "2.7.18 " + name, boot27().with(name).run("-"), keys);
      row("P7", "4.2.1  " + name, boot42(ALL).with(name).run("-"), keys);
    }
    row(
        "P7",
        "4.2.1  after-old-name + replacements",
        boot42(ALL).with("after-old-name").with("replacements").run("-"),
        keys);
    // the other starter pulls DataSourceAutoConfiguration forward, and the broken one works by luck
    row(
        "P7",
        "4.2.1  both starters together",
        boot42(ALL).with("after-old-name").with("after-new-name").run("-"),
        keys);
    excerpt(
        "P7 4.2.1  after-old-name",
        boot42(ALL).with("after-old-name").run("-", "--debug"),
        "AfterOldNameAutoConfiguration");
  }

  static void classic() throws Exception {
    section("7 spring-boot-starter-classic");
    String[] keys = {"flyway", "table", "files", "candidates", "active"};
    Result needed = boot42(ALL).run("-"),
        classic = new Child(jars("classic", ALL), List.of()).run("-");
    row("P9", "only the modules needed", needed, keys);
    row("P9", "classic", classic, keys);
    var extra = new ArrayList<>(List.of(classic.get("activeNames").split(",")));
    extra.removeAll(List.of(needed.get("activeNames").split(",")));
    extra.forEach(name -> System.out.println("P9 active only with classic: " + name));
  }

  // --- exercise

  static void exercise(Path classes) throws Exception {
    if (!Files.isDirectory(classes))
      throw new IllegalArgumentException("not a directory: " + classes);
    section("exercise");
    var child = new Child(jars("boot42", ALL), List.of(classes));
    var used = "org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration";
    var stale = "--spring.autoconfigure.exclude=" + OLD;
    boolean ok = true;
    // modern has an application.yml of its own, it must not be read here
    var config = "--spring.config.name=none";
    var plain = child.run("-", config);
    ok &=
        check(
            "registered and active without any property",
            !"none".equals(plain.get("excludeCheck")) && !plain.warns(""),
            plain);
    var one = child.run("-", config, stale);
    ok &= check("a name that is not on the classpath is a WARN", one.warns(OLD), one);
    var list =
        child.run(
            "-",
            config,
            "--spring.autoconfigure.exclude[0]=" + used,
            "--spring.autoconfigure.exclude[1]=" + OLD);
    ok &= check("the same when written as a YAML list", list.warns(OLD), list);
    ok &= check("a name that does exist is not reported", !list.warns(used), list);
    var off = child.run("-", config, stale, "--lab.exclude-check.enabled=false");
    ok &=
        check(
            "lab.exclude-check.enabled=false switches it off",
            "none".equals(off.get("excludeCheck")) && !off.warns(OLD),
            off);
    var own = child.run("OwnExcludeCheck", config, stale);
    ok &= check("backs off when the application has its own bean", !own.warns(OLD), own);
    System.out.println(ok ? "EXERCISE PASSED" : "EXERCISE FAILED");
    if (!ok) System.exit(1);
  }

  static boolean check(String what, boolean expected, Result result) {
    boolean ok = expected && result.exit == 0;
    System.out.println((ok ? "PASS " : "FAIL ") + what);
    if (!ok)
      System.out.println(
          "     exit="
              + result.exit
              + " excludeCheck="
              + result.get("excludeCheck")
              + ", WARN/ERROR lines: "
              + result.problems());
    return ok;
  }

  // --- child JVMs

  static Child boot27() throws IOException {
    return new Child(jars("boot27", ALL), List.of());
  }

  static Child boot42(Predicate<String> keep) throws IOException {
    return new Child(jars("boot42", keep), List.of());
  }

  static List<Path> jars(String directory, Predicate<String> keep) throws IOException {
    try (var files = Files.list(TARGET.resolve("lib").resolve(directory))) {
      return files.filter(p -> keep.test(p.getFileName().toString())).sorted().toList();
    }
  }

  record Child(List<Path> jars, List<Path> directories) {
    Child with(String registration) {
      var path = TARGET.resolve("registration").resolve(registration);
      if (!Files.isDirectory(path)) throw new IllegalArgumentException("no " + path);
      return new Child(jars, Stream.concat(directories.stream(), Stream.of(path)).toList());
    }

    Result run(String... args) throws Exception {
      var classpath =
          Stream.of(Stream.of(JAR), directories.stream(), jars.stream())
              .flatMap(s -> s)
              .map(Path::toString)
              .collect(Collectors.joining(File.pathSeparator));
      var command =
          new ArrayList<>(
              List.of(
                  Path.of(System.getProperty("java.home"), "bin/java").toString(),
                  "-cp",
                  classpath,
                  "lab.autoconfig.App"));
      command.addAll(List.of(args));
      // otherwise almost every row warns that the database is newer than the one Flyway was tested
      // with
      command.add("--logging.level.org.flywaydb.core.internal.database.base.Database=error");
      var out = Files.createTempFile("lesson12", ".log");
      try {
        var process =
            new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(out.toFile())
                .start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
          process.destroyForcibly().waitFor();
          throw new IllegalStateException("killed after 60 s: " + List.of(args));
        }
        return new Result(process.exitValue(), Files.readAllLines(out));
      } finally {
        Files.delete(out);
      }
    }
  }

  record Result(int exit, List<String> lines) {
    String get(String key) {
      return lines.stream()
          .filter(l -> l.startsWith("@" + key + "="))
          .map(l -> l.substring(key.length() + 2))
          .findFirst()
          .orElse("-");
    }

    List<String> problems() {
      return lines.stream().filter(l -> l.contains(" WARN ") || l.contains(" ERROR ")).toList();
    }

    boolean warns(String text) {
      return lines.stream().anyMatch(l -> l.contains(" WARN ") && l.contains(text));
    }
  }

  static void section(String title) {
    System.out.println("\n== " + title);
  }

  /**
   * A row that is expected to start. A crash would look like "bean absent", so it stops the
   * program.
   */
  static void row(String prediction, String name, Result result, String... keys) {
    if (result.exit != 0)
      throw new IllegalStateException(
          name + " exited with " + result.exit + "\n" + String.join("\n", result.lines));
    Map<String, String> values = new LinkedHashMap<>();
    for (var key : keys) values.put(key, result.get(key));
    System.out.printf(
        "%s %-36s %s, WARN/ERROR lines: %d%n",
        prediction,
        name,
        values.entrySet().stream()
            .map(e -> e.getKey() + "=" + e.getValue())
            .collect(Collectors.joining(", ")),
        result.problems().size());
    result.problems().forEach(l -> System.out.println("     " + l));
  }

  /**
   * A row that is expected to fail: exit code and what the failure analysis tells the developer.
   */
  static void failure(String prediction, String name, Result result) {
    System.out.printf("%s %-36s exit=%d%n", prediction, name, result.exit);
    int from = result.lines.indexOf("Description:");
    int failed = 0;
    while (failed < result.lines.size()
        && !result.lines.get(failed).contains("Application run failed")) failed++;
    if (from < 0)
      result.lines.stream()
          .skip(failed + 1)
          .filter(l -> !l.isBlank())
          .takeWhile(l -> !l.startsWith("\tat "))
          .forEach(l -> System.out.println("     | " + l));
    else
      result.lines.subList(from + 1, result.lines.size()).stream()
          .filter(l -> !l.isBlank())
          .forEach(l -> System.out.println("     | " + l));
  }

  /** The paragraphs of the condition report that start with this class name. */
  static void excerpt(String label, Result result, String source) {
    boolean inside = false, any = false;
    for (var line : result.lines) {
      if (line.startsWith("Positive matches:") || line.startsWith("Negative matches:"))
        System.out.println(label + " | " + line);
      boolean head = line.startsWith("   ") && !line.startsWith("    ");
      if (head)
        inside =
            line.strip().startsWith(source + ":") || line.strip().startsWith(source + " matched");
      if (line.isBlank()) inside = false;
      if (inside) {
        System.out.println(label + " | " + line);
        any = true;
      }
    }
    if (!any) System.out.println(label + " | the report does not mention " + source);
  }
}
