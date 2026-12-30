package lab.probe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/// Prints one line per check and ends with exit code 0. The checker reads the lines:
///
/// ```text
/// CHECK ok <what>
/// CHECK FAILED <what>
/// ```
///
/// With the environment variable `LAB_BREAK=1`, take away what the component needs to work (its
/// rule, its annotation, its server address). At least one check has to print FAILED then.
@SpringBootApplication
public class Probe {
  public static void main(String[] args) {
    try (var context = SpringApplication.run(Probe.class, args)) {
      var broken = "1".equals(System.getenv("LAB_BREAK"));
      check("nothing is checked yet, broken=" + broken, false);
    }
  }

  private static void check(String what, boolean ok) {
    System.out.println("CHECK " + (ok ? "ok " : "FAILED ") + what);
  }
}
