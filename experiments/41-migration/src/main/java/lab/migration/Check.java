package lab.migration;

import java.io.DataInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/// Checks the exercise at any hop. It builds a copy with the JDK that `java.version` in the pom
/// names, starts it without any JVM flags and compares four answers, character by character, with
/// those of the start.
///
/// ```
/// LAB_CHECK=<directory> bin/lesson 41-migration
/// ```
class Check {
  static final List<String> HOPS =
      List.of("2.7 + 11", "2.7 + 17", "3.5 + 17", "3.5 + 25", "4.0 + 25", "4.2 + 25");

  record Ask(String path, int status, String body, String... headers) {}

  static final List<Ask> ASKS =
      List.of(
          new Ask(
              "/fares?from=HKG&to=TPE",
              200,
              """
              {"flight_no":"HKGTPE101","depart_label":"8:30 AM","lowest_price":880.50}\
              """),
          new Ask(
              "/fares/1",
              200,
              "{\"self\":\"https://api.example.com/partner/fares/1\"}",
              "X-Forwarded-Proto",
              "https",
              "X-Forwarded-Host",
              "api.example.com",
              "X-Forwarded-Prefix",
              "/partner"),
          new Ask("/fares/101", 404, "{\"code\":404}"),
          new Ask("/signature", 200, "{\"text\":\"LocalDate|year=2027|month=3|day=1\"}"));

  static boolean run(Path root, Path dir) throws Exception {
    var recipe = System.getenv("LAB_RECIPE");
    if (recipe != null && !rewrite(dir.toAbsolutePath().normalize(), recipe)) return false;
    var project = new Project(dir.toAbsolutePath().normalize(), "exercise");
    int java = javaVersion(project.dir);
    var jdk = Shell.jdk(java);

    var built = project.build(jdk);
    if (!built.ok()) {
      say(false, "compiles with JDK " + java);
      Main.print(Project.errors(built.out()), 8);
      return false;
    }
    say(true, "compiles with JDK " + java);
    var hop = hop(project.jar());
    boolean ok =
        say(HOPS.contains(hop), "Boot and class files are at " + hop + ", one of the hops");
    try (var s =
        new Service(
            jdk,
            List.of(),
            Map.of("LC_ALL", "en_US.UTF-8"),
            List.of("-jar", project.jar().toString()),
            List.of("--server.port={port}"),
            "/fares/1")) {
      if (!s.up) {
        say(false, "starts");
        Main.print(s.whyNot(), 3);
        return false;
      }
      say(true, "starts");
      for (var ask : ASKS) ok &= ask(s.port, ask);
    }
    if (ok && hop.equals(HOPS.getLast())) System.out.println("EXERCISE PASSED");
    else System.out.println(ok ? "HOP PASSED, the last one is " + HOPS.getLast() : "NOT YET");
    return ok;
  }

  private static boolean rewrite(Path dir, String recipe) throws Exception {
    var r = Project.rewriteInPlace(dir, Shell.jdk(javaVersion(dir)), recipe);
    say(r.ok(), "ran " + recipe);
    r.out()
        .lines()
        .filter(l -> l.contains("Changes have been made to") || l.startsWith("[ERROR]"))
        .limit(20)
        .forEach(l -> System.out.println("       " + l.replace(dir.toString(), "")));
    return r.ok();
  }

  private static int javaVersion(Path dir) throws Exception {
    var pom = Files.readString(dir.resolve("pom.xml"));
    var m = Pattern.compile("<java.version>(\\d+)</java.version>").matcher(pom);
    if (!m.find()) throw new IllegalStateException("pom.xml has no <java.version>");
    return Integer.parseInt(m.group(1));
  }

  private static boolean ask(int port, Ask ask) throws Exception {
    var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + ask.path));
    if (ask.headers.length > 0) b.headers(ask.headers);
    try (var http = HttpClient.newHttpClient()) {
      var r = http.send(b.build(), BodyHandlers.ofString());
      var d =
          Samples.diff(
              new Samples.Answer(ask.status, ask.body),
              new Samples.Answer(r.statusCode(), r.body()));
      boolean same = d.isEmpty() && r.body().equals(ask.body);
      say(same, "GET " + ask.path);
      d.forEach((k, v) -> System.out.println("       " + k + ": " + escape(v)));
      if (d.isEmpty() && !same)
        System.out.println("       same fields, other text: " + escape(r.body()));
      return same;
    }
  }

  /** Makes characters visible that look like others on a terminal. */
  private static String escape(String s) {
    var out = new StringBuilder();
    s.chars().forEach(c -> out.append(c < 127 ? "" + (char) c : "\\u%04x".formatted(c)));
    return out.toString();
  }

  /** Read from the jar, not from the pom. */
  private static String hop(Path jar) throws Exception {
    try (var file = new JarFile(jar.toFile())) {
      var boot = "?";
      for (var e : file.stream().toList()) {
        var m = Pattern.compile("lib/spring-boot-(\\d+\\.\\d+)\\.\\d+\\.jar").matcher(e.getName());
        if (m.find()) boot = m.group(1);
      }
      var app = file.getEntry("BOOT-INF/classes/lab/fares/FaresApp.class");
      try (var in = new DataInputStream(file.getInputStream(app))) {
        in.readInt();
        in.readUnsignedShort();
        return boot + " + " + (in.readUnsignedShort() - 44);
      }
    }
  }

  private static boolean say(boolean ok, String what) {
    System.out.println((ok ? "PASS  " : "FAIL  ") + what);
    return ok;
  }
}
