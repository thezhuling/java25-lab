package lab.testing.run;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// Not an experiment, this checks the exercise after a build that ran the tests:
///
/// ```
/// LAB_CHECK=modern/target bin/lesson 18-testing
/// ```
///
/// It only reads the reports and the compiled test classes. It cannot tell whether an assertion is
/// worth anything.
class ExerciseCheck {
  record Suite(String name, int tests, int bad, String xml) {}

  static int failed;

  static boolean run(Path target) throws Exception {
    var suites =
        read(target.resolve("surefire-reports"), ".xml").stream()
            .map(ExerciseCheck::suite)
            .toList();
    for (var s : suites)
      System.out.println(
          "        " + s.name + ": " + s.tests + " tests, " + s.bad + " failed or skipped");
    check(
        !suites.isEmpty() && suites.stream().allMatch(s -> s.tests > 0 && s.bad == 0),
        "the build ran tests, none failed, none skipped");

    var classes = read(target.resolve("test-classes"), ".class");
    check(
        uses(classes, "org/springframework/test/web/servlet/client/RestTestClient"),
        "a test uses RestTestClient");
    check(
        !uses(classes, "org/springframework/boot/resttestclient/TestRestTemplate"),
        "no test uses TestRestTemplate, deprecated since Boot 4.2");
    check(
        uses(
            classes,
            "Lorg/springframework/boot/testcontainers/service/connection/ServiceConnection;"),
        "a container is annotated with @ServiceConnection");
    check(
        uses(classes, "org/testcontainers/mysql/MySQLContainer")
            && !uses(classes, "org/testcontainers/containers/MySQLContainer"),
        "the container class is org.testcontainers.mysql.MySQLContainer");
    long started =
        suites.stream()
            .mapToLong(s ->
                Pattern.compile("Container mysql:8\\.4 started in")
                    .matcher(s.xml)
                    .results()
                    .count())
            .sum();
    check(started == 1, "the build started exactly one mysql:8.4 container, saw " + started);
    check(
        suites.stream()
            .noneMatch(s -> Pattern.compile("[/\\\\]h2-[\\d.]+\\.jar").matcher(s.xml).find()),
        "H2 is not on the test class path");
    System.out.println(failed == 0 ? "EXERCISE PASSED" : "EXERCISE FAILED, " + failed + " checks");
    return failed == 0;
  }

  static Suite suite(String xml) {
    var head =
        xml.substring(xml.indexOf("<testsuite "), xml.indexOf('>', xml.indexOf("<testsuite ")));
    return new Suite(
        attribute(head, "name"),
        number(head, "tests"),
        number(head, "failures") + number(head, "errors") + number(head, "skipped"),
        xml);
  }

  static int number(String head, String name) {
    return Integer.parseInt(attribute(head, name));
  }

  static String attribute(String head, String name) {
    var m = Pattern.compile("\\s" + name + "=\"([^\"]*)\"").matcher(head);
    return m.find() ? m.group(1) : "0";
  }

  static boolean uses(List<String> classes, String constant) {
    return classes.stream().anyMatch(c -> c.contains(constant));
  }

  static List<String> read(Path dir, String suffix) throws Exception {
    if (!Files.isDirectory(dir)) return List.of();
    try (Stream<Path> files = Files.walk(dir)) {
      var result = new java.util.ArrayList<String>();
      for (var f : files.filter(p -> p.toString().endsWith(suffix)).sorted().toList())
        result.add(Files.readString(f, StandardCharsets.ISO_8859_1));
      return result;
    }
  }

  static void check(boolean ok, String what) {
    if (!ok) failed++;
    System.out.println((ok ? "ok      " : "FAILED  ") + what);
  }
}
