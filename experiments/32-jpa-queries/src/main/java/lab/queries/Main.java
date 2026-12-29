package lab.queries;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Locale;
import lab.queries.data.Paging;

/**
 * Lesson 32: queries over associations and with optional conditions. Counts statements, measures no
 * times. Uses H2. LAB_MYSQL=1 runs only part 4, on the MySQL of bin/up with a database lesson_32
 * that is dropped afterwards. LAB_CHECK=modern/target/modern.jar bin/lesson 32-jpa-queries checks
 * the exercise instead, that needs the MySQL of bin/up.
 */
public class Main {
  static final Path TARGET =
      Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().getPath()).getParent();

  public static void main(String[] args) throws Exception {
    Locale.setDefault(Locale.ENGLISH);
    var check = System.getenv("LAB_CHECK");
    if (check != null && !check.isBlank())
      System.exit(ExerciseCheck.run(Path.of(check).toAbsolutePath()));
    if ("1".equals(System.getenv("LAB_MYSQL"))) {
      mysql();
      System.exit(0);
    }
    section("1 rename a field, who notices it");
    Rename.run();
    section("2 optional conditions");
    Conditions.run();
    section("3 one query per row, and how to get rid of it");
    Fetching.run();
    section("4 a page of quotes with their offers");
    Paging.main(args);
    boot40();
    section("5 what else goes wrong");
    Fetching.traps();
    section("6 optional: one condition for select, count, update and delete");
    Reuse.run();
    System.exit(0);
  }

  /** Part 4 against MySQL, because the SQL for pages depends on the database. */
  static void mysql() throws Exception {
    section("4 a page of quotes with their offers, on MySQL");
    ExerciseCheck.db =
        DriverManager.getConnection(ExerciseCheck.SERVER + ExerciseCheck.OPTIONS, "root", "lab");
    Runtime.getRuntime().addShutdownHook(new Thread(ExerciseCheck::drop));
    ExerciseCheck.execute("drop database if exists lesson_32", "create database lesson_32");
    System.setProperty("lab.url", ExerciseCheck.SERVER + "lesson_32" + ExerciseCheck.OPTIONS);
    System.setProperty("spring.datasource.username", "root");
    System.setProperty("spring.datasource.password", "lab");
    Paging.main(new String[0]);
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }

  /** Paging once more, compiled and run with Boot 4.0.11, which brings Hibernate 7.2. */
  static void boot40() throws Exception {
    var home = TARGET.resolve("boot-4.0");
    if (!Files.isDirectory(home.resolve("dependency")))
      throw new IllegalStateException("no " + home);
    var java = Path.of(System.getProperty("java.home"), "bin/java").toString();
    int exit =
        new ProcessBuilder(
                java,
                "-cp",
                home.resolve("classes") + File.pathSeparator + home.resolve("dependency") + "/*",
                Paging.class.getName())
            .inheritIO()
            .start()
            .waitFor();
    if (exit != 0) throw new IllegalStateException("Boot 4.0 ended with " + exit);
  }
}
