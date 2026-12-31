package lab.upgrade;

import java.nio.file.Path;

/// JDBC 4.5 behind a pool, and one jar moved from JDK 25 to 27.
///
/// ```bash
/// bin/lesson 44-jdk27-upgrade
/// LAB_CHECK=experiments/44-jdk27-upgrade/exercise bin/lesson 44-jdk27-upgrade
/// LAB_MODERN=modern/target/modern.jar bin/lesson 44-jdk27-upgrade
/// ```
///
/// Needs `LAB_NEWER_JDK` (27) and the MySQL of `bin/up`. It creates the database `lesson_44` there
/// and drops it afterwards. The second command checks the exercise, the third starts a Boot jar on
/// the newer JDK three times and reports what it finds.
public class Main {
  public static void main(String[] args) throws Exception {
    var exercise = System.getenv("LAB_CHECK");
    var modern = System.getenv("LAB_MODERN");
    if (exercise != null) System.exit(ExerciseCheck.run(Path.of(exercise)) ? 0 : 1);
    System.out.println("25: " + Child.version(Child.OLD) + "\n27: " + Child.version(Child.NEW));
    if (modern != null) {
      ModernOnNewer.run(Path.of(modern));
      return;
    }
    Quoting.run();
    FinalFields.run();
    Defaults.run();
    OldCache.run();
    Timeouts.run();
  }

  static void title(String text) {
    System.out.println("\n== " + text);
  }
}
