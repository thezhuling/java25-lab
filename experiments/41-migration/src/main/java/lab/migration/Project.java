package lab.migration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** A copy of a project in a throwaway git repository, so every step can be counted and undone. */
class Project {
  static final String PLUGIN = "org.openrewrite.maven:rewrite-maven-plugin:6.46.1:run";
  static final String RECIPES =
      "org.openrewrite.recipe:rewrite-spring:6.37.1,"
          + "org.openrewrite.recipe:rewrite-migrate-java:3.42.1";

  final Path dir;
  private final Path settings;

  Project(Path source, String name) throws Exception {
    dir = Shell.temp.resolve(name);
    Shell.copy(source, dir);
    Files.writeString(dir.resolve(".gitignore"), "target/\n");
    settings = settings();
    git("init", "-q");
    commit("start");
  }

  /** An existing directory, changed in place. */
  private Project(Path dir) throws IOException {
    this.dir = dir;
    settings = settings();
  }

  static Shell.Result rewriteInPlace(Path dir, Path jdk, String recipe) throws Exception {
    return new Project(dir).rewrite(jdk, recipe);
  }

  /** Only the first mirror of the user's settings: OpenRewrite asks every repository it finds. */
  private static Path settings() throws IOException {
    var file = Shell.temp.resolve("settings.xml");
    if (Files.exists(file)) return file;
    var user = Path.of(System.getProperty("user.home"), ".m2/settings.xml");
    var text = Files.exists(user) ? Files.readString(user) : "";
    var m = Pattern.compile("<mirror>(.*?)</mirror>", Pattern.DOTALL).matcher(text);
    var mirror = "";
    if (m.find()) {
      var one = m.group(1);
      mirror =
          "<mirrors><mirror>"
              + element(one, "id")
              + "<mirrorOf>*</mirrorOf>"
              + element(one, "url")
              + "</mirror></mirrors>";
    }
    return Files.writeString(file, "<settings>" + mirror + "</settings>");
  }

  private static String element(String xml, String name) {
    var m = Pattern.compile("<" + name + ">[^<]*</" + name + ">").matcher(xml);
    return m.find() ? m.group() : "";
  }

  Shell.Result mvn(Path jdk, String... args) throws Exception {
    var command = new ArrayList<>(List.of("mvn", "-B", "-s", settings.toString()));
    Collections.addAll(command, args);
    return Shell.run(
        dir, Map.of("JAVA_HOME", jdk.toString(), "MAVEN_OPTS", ""), command.toArray(String[]::new));
  }

  Shell.Result build(Path jdk) throws Exception {
    return mvn(jdk, "-q", "clean", "package");
  }

  Shell.Result rewrite(Path jdk, String recipe) throws Exception {
    return mvn(
        jdk,
        PLUGIN,
        "-Drewrite.recipeArtifactCoordinates=" + RECIPES,
        "-Drewrite.activeRecipes=" + recipe);
  }

  Path jar() throws IOException {
    try (var files = Files.list(dir.resolve("target"))) {
      return files.filter(f -> f.toString().endsWith(".jar")).findFirst().orElseThrow();
    }
  }

  String git(String... args) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                "git",
                "-c",
                "user.name=lab",
                "-c",
                "user.email=lab@example.invalid",
                "-c",
                "commit.gpgsign=false",
                "-c",
                "core.hooksPath=/dev/null"));
    Collections.addAll(command, args);
    var r = Shell.run(dir, Map.of(), command.toArray(String[]::new));
    if (!r.ok()) throw new IllegalStateException(args[0] + ": " + r.out());
    return r.out();
  }

  void commit(String message) throws Exception {
    git("add", "-A");
    git("commit", "-q", "--allow-empty", "-m", message);
  }

  void undo() throws Exception {
    git("checkout", "-q", "--", ".");
    git("clean", "-fdq");
  }

  /** Fails loudly when the text is not there: a patch that does nothing must not look like one. */
  void replace(String file, String old, String now) throws IOException {
    var f = dir.resolve(file);
    var text = Files.readString(f);
    if (!text.contains(old)) throw new IllegalStateException(file + " does not contain " + old);
    Files.writeString(f, text.replace(old, now));
  }

  void replaceVersion(String after, String version) throws IOException {
    var f = dir.resolve("pom.xml");
    var m = Pattern.compile("(" + after + "\\s*)[^<]+(<)").matcher(Files.readString(f));
    if (!m.find()) throw new IllegalStateException("pom.xml does not contain " + after);
    Files.writeString(f, m.replaceFirst("$1" + version + "$2"));
  }

  static final String BOOT = "<artifactId>spring-boot-starter-parent</artifactId>\\s*<version>";
  static final String JAVA = "<java.version>";
  static final String CLOUD = "<spring-cloud.version>";
  static final String MYBATIS = "<artifactId>mybatis-spring-boot-starter</artifactId>\\s*<version>";

  String versions() throws IOException {
    return "Boot %s, Java %s, Spring Cloud %s, MyBatis starter %s"
        .formatted(version(BOOT), version(JAVA), version(CLOUD), version(MYBATIS));
  }

  private String version(String after) throws IOException {
    var m =
        Pattern.compile(after + "\\s*([^<]+)<").matcher(Files.readString(dir.resolve("pom.xml")));
    return m.find() ? m.group(1) : "?";
  }

  /** The changed lines of the last commit, or of the working tree. */
  List<String> changes() throws Exception {
    var lines = new ArrayList<String>();
    for (var l : git("show", "--numstat", "--format=", "HEAD").lines().toList()) {
      var part = l.split("\t");
      lines.add("%s +%s -%s".formatted(part[2], part[0], part[1]));
    }
    return lines;
  }

  List<String> diff() throws Exception {
    return git("show", "-U0", "--format=", "HEAD")
        .lines()
        .filter(l -> l.startsWith("+") || l.startsWith("-"))
        .filter(l -> !l.startsWith("--- "))
        .toList();
  }

  /** Compiler and Maven errors, each once, without paths. */
  static List<String> errors(String out) throws IOException {
    var seen = new LinkedHashSet<String>();
    for (var l : out.lines().toList()) {
      if (!l.startsWith("[ERROR]")) continue;
      var m = Pattern.compile("([\\w-]+\\.java):\\[(\\d+),\\d+\\] (.*)").matcher(l);
      if (m.find()) seen.add(m.group(1) + ":" + m.group(2) + " " + m.group(3));
    }
    if (seen.isEmpty())
      out.lines()
          .filter(l -> l.startsWith("[ERROR]") && l.length() > 12 && !l.contains(" switch"))
          .limit(3)
          .forEach(seen::add);
    var result = new ArrayList<String>();
    for (var s : seen) result.add(Shell.clean(s));
    return result;
  }
}
