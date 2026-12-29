package lab.migrate;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern bin/lesson 24-feign-migration
/// ```
///
/// Builds copies of modern under runs/: one as it is, and five with one mistake each.
/// SupplierContractTest has to notice all five. Needs no database and no Docker.
class ExerciseCheck {
  static final String TEST = "SupplierContractTest";
  static int failed;

  record Mistake(String name, String what, UnaryOperator<String> edit) {}

  static void run(Path modern) throws Exception {
    Path root = modern;
    while (root != null && !Files.exists(root.resolve("bin/build"))) root = root.getParent();
    if (root == null || !Files.exists(modern.resolve("pom.xml")))
      throw new IllegalArgumentException(
          "LAB_CHECK must be the directory modern of this repository");
    onlyTests(root, modern);
    var mistakes =
        List.of(
            new Mistake(
                "alpha-param",
                "alpha sends \"to\" under another name",
                s -> rename(s, "/alpha", "to")),
            new Mistake(
                "beta-param",
                "beta sends \"date\" under another name",
                s -> rename(s, "/beta", "date")),
            new Mistake("alpha-accept", "alpha accepts only text/csv", ExerciseCheck::accept),
            new Mistake(
                "gamma-type",
                "gamma has another content type",
                s ->
                    !s.contains("/gamma")
                        ? s
                        : s.replace("APPLICATION_OCTET_STREAM", "TEXT_PLAIN")
                            .replace("application/octet-stream", "text/plain")),
            new Mistake(
                "gamma-charset",
                "gamma is encoded in UTF-8",
                s -> s.contains("演示旅行社") ? s.replace("\"GB18030\"", "\"UTF-8\"") : s));
    var work = root.resolve("runs/check-24");
    delete(work);
    try {
      var modules = new LinkedHashMap<String, Mistake>();
      copy(modern, work.resolve("as-it-is"));
      modules.put("as-it-is", null);
      for (var m : mistakes) {
        copy(modern, work.resolve(m.name));
        if (edit(work.resolve(m.name).resolve("src/main/java"), m.edit)) modules.put(m.name, m);
        else
          verdict(
              false,
              m.what,
              "the check found nothing to change in src/main/java, is the interface written another"
                  + " way?");
      }
      var command = new ArrayList<>(List.of(root.resolve("bin/build").toString()));
      modules.keySet().forEach(n -> command.add("runs/check-24/" + n));
      var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
      builder.environment().put("MVN_ARGS", "-Dtest=" + TEST);
      var p = builder.start();
      p.getInputStream().readAllBytes(); // the reports say more than the exit code
      p.waitFor();
      for (var m : modules.entrySet())
        judge(
            work.resolve(m.getKey()),
            m.getValue(),
            "runs/build-runs-check-24-" + m.getKey() + ".txt");
    } finally {
      delete(work);
    }
    System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED");
    System.exit(failed == 0 ? 0 : 1);
  }

  /**
   * Changes the name of the parameter in the first method after the path: @RequestParam("to")
   * String to, or without a name.
   */
  static String rename(String source, String path, String parameter) {
    int at = source.indexOf('"' + path);
    if (at < 0) return source;
    var named = Pattern.compile("@RequestParam\\(([^)]*)\"" + parameter + "\"([^)]*)\\)");
    var plain = Pattern.compile("@RequestParam(\\s+(?:final\\s+)?String\\s+" + parameter + "\\b)");
    var rest = source.substring(at);
    var n = named.matcher(rest);
    var p = plain.matcher(rest);
    int first = n.find() ? n.start() : Integer.MAX_VALUE,
        second = p.find() ? p.start() : Integer.MAX_VALUE;
    if (first == Integer.MAX_VALUE && second == Integer.MAX_VALUE) return source;
    return source.substring(0, at)
        + (first < second
            ? n.replaceFirst("@RequestParam($1\"" + parameter + "x\"$2)")
            : p.replaceFirst("@RequestParam(\"" + parameter + "x\")$1"));
  }

  /** Sets accept in the annotation that has the path of alpha. */
  static String accept(String source) {
    var m = Pattern.compile("@(Get|Http)Exchange\\(([^)]*\"/alpha[^)]*)\\)").matcher(source);
    if (!m.find()) return source;
    var arguments = m.group(2);
    if (arguments.contains("accept"))
      arguments = arguments.replaceAll("accept\\s*=\\s*(\\{[^}]*}|[^,]*)", "accept = \"text/csv\"");
    else
      arguments =
          (arguments.strip().startsWith("\"") ? "value = " : "")
              + arguments
              + ", accept = \"text/csv\"";
    return source.substring(0, m.start(2)) + arguments + source.substring(m.end(2));
  }

  static boolean edit(Path dir, UnaryOperator<String> edit) throws IOException {
    boolean changed = false;
    List<Path> files;
    try (var all = Files.walk(dir)) {
      files = all.filter(f -> f.toString().endsWith(".java")).sorted().toList();
    }
    for (var f : files) {
      String before = Files.readString(f), after = edit.apply(before);
      if (!after.equals(before)) {
        Files.writeString(f, after);
        changed = true;
      }
    }
    return changed;
  }

  static void judge(Path module, Mistake mistake, String log) {
    int tests = 0, failures = 0, errors = 0;
    try (var reports = Files.walk(module.resolve("target"))) {
      for (var r :
          reports
              .filter(f -> f.getFileName().toString().matches("TEST-.*" + TEST + "\\.xml"))
              .toList()) {
        var head = Files.readString(r).split("<testcase")[0];
        tests += number(head, "tests");
        failures += number(head, "failures");
        errors += number(head, "errors");
      }
    } catch (IOException e) {
      /* nothing was built, counts stay 0 */
    }
    var seen = tests + " tests, " + failures + " failed, " + errors + " ended with an exception";
    if (mistake == null)
      verdict(
          tests > 0 && failures + errors == 0,
          "modern as it is: " + TEST + " is green",
          tests > 0 ? seen : "no test ran, see " + log);
    else
      verdict(
          failures > 0,
          mistake.what + ": the test is red",
          tests == 0 ? "no test ran, see " + log : seen);
  }

  static int number(String xml, String name) {
    var m = Pattern.compile("\\b" + name + "=\"(\\d+)\"").matcher(xml);
    return m.find() ? Integer.parseInt(m.group(1)) : 0;
  }

  /** Compared with the branch of the previous exercise, if there is one. */
  static void onlyTests(Path root, Path modern) throws Exception {
    var git = List.of("git", "-C", root.toString());
    if (Main.output(with(git, "rev-parse", "--verify", "--quiet", "exercise-23")).isBlank()) {
      System.out.println("SKIP  no branch exercise-23, not checked: only src/test has changed");
      return;
    }
    var name = root.relativize(modern) + "/";
    var changed =
        (Main.output(with(git, "diff", "--name-only", "exercise-23", "--", name))
                + Main.output(with(git, "ls-files", "--others", "--exclude-standard", name)))
            .lines()
            .filter(f -> !f.startsWith(name + "src/test/"))
            .toList();
    verdict(changed.isEmpty(), "only src/test has changed since exercise-23", changed);
  }

  static String[] with(List<String> command, String... more) {
    var all = new ArrayList<>(command);
    all.addAll(List.of(more));
    return all.toArray(String[]::new);
  }

  static void copy(Path from, Path to) throws IOException {
    try (var files = Files.walk(from)) {
      for (var f : files.filter(f -> !f.startsWith(from.resolve("target"))).toList()) {
        var target = to.resolve(from.relativize(f).toString());
        if (Files.isDirectory(f)) Files.createDirectories(target);
        else Files.copy(f, target);
      }
    }
  }

  static void delete(Path dir) throws IOException {
    if (!Files.exists(dir)) return;
    try (var files = Files.walk(dir)) {
      files.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
    }
  }

  static void verdict(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "   " + seen));
  }
}
