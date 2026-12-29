package lab.mix;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

/**
 * Compiles variants/NAME and runs it with the libraries of this jar. All libraries of MyBatis are
 * replaced where target/variants/NAME brings its own.
 */
class Variants {
  static void run(Database db) throws Exception {
    var jar = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
    var work = Files.createTempDirectory("lesson-34");
    try {
      try (var file = new JarFile(jar.toFile())) {
        for (var e : file.stream().filter(e -> !e.isDirectory()).toList()) {
          if (!e.getName().startsWith("BOOT-INF/")) continue;
          var target = work.resolve(e.getName());
          Files.createDirectories(target.getParent());
          try (var in = file.getInputStream(e)) {
            Files.copy(in, target);
          }
        }
      }
      for (var name : List.of("old", "pagehelper", "plus")) {
        db.reset();
        System.out.println("\nP9 # " + name);
        var path = classPath(name, jar.getParent(), work.resolve("BOOT-INF"));
        System.out.println(
            "P9   "
                + path.stream()
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.matches("(mybatis|pagehelper|jsqlparser).*jar"))
                    .sorted()
                    .toList());
        var classes = Files.createDirectories(work.resolve(name));
        var cp = path.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
        var source = jar.getParent().resolveSibling("variants").resolve(name).resolve("Demo.java");
        int compiled =
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    null,
                    null,
                    "-proc:none",
                    "-parameters",
                    "-cp",
                    cp,
                    "-d",
                    classes.toString(),
                    source.toString());
        if (compiled != 0) throw new IllegalStateException(name + " does not compile");
        run(classes + File.pathSeparator + cp);
      }
    } finally {
      try (var files = Files.walk(work)) {
        for (var p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
      }
    }
  }

  private static List<Path> classPath(String name, Path target, Path boot) throws Exception {
    var path = new ArrayList<Path>();
    path.add(boot.resolve("classes/")); // for Trace, the variants do not scan lab.mix
    try (Stream<Path> own = Files.list(target.resolve("variants").resolve(name));
        Stream<Path> libs = Files.list(boot.resolve("lib"))) {
      own.forEach(path::add);
      boolean replace = !name.equals("pagehelper");
      libs.filter(p -> !(replace && p.getFileName().toString().startsWith("mybatis")))
          .forEach(path::add);
    }
    return path;
  }

  private static void run(String cp) throws Exception {
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-cp",
                cp,
                "variant.Demo",
                "--spring.datasource.url=" + Database.URL)
            .redirectErrorStream(true)
            .start();
    Proc.all.add(process);
    try (var out = process.inputReader()) {
      out.lines().forEach(l -> System.out.println("P9   " + l));
    }
    System.out.println("P9   exit code " + process.waitFor());
    Proc.all.remove(process);
  }
}
