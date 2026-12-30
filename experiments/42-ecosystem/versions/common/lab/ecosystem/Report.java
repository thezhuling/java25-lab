package lab.ecosystem;

import java.util.concurrent.Callable;
import java.util.function.Predicate;

/** What a child JVM prints for the launcher, one line per check. */
public class Report {
  /** A function the component must have. The verdict depends on it. */
  public static void need(String id, String what, Callable<?> action, Predicate<Object> expected) {
    line("NEED", id, what, action, expected);
  }

  /** The counter-test: without the thing under test, or used wrongly, the result must differ. */
  public static void control(
      String id, String what, Callable<?> action, Predicate<Object> expected) {
    line("CTRL", id, what, action, expected);
  }

  /** Only shown. */
  public static void info(String id, String what, Callable<?> action) {
    line("INFO", id, what, action, x -> true);
  }

  private static void line(
      String kind, String id, String what, Callable<?> action, Predicate<Object> expected) {
    Object got;
    boolean ok;
    try {
      got = action.call();
      ok = expected.test(got);
    } catch (Throwable e) {
      got = "threw " + reason(e);
      ok = false;
    }
    System.out.println(
        String.join("|", "@" + kind, id, ok ? "ok" : "FAILED", what, oneLine(String.valueOf(got))));
  }

  /** Runs the action and returns the exception as text, for calls that are supposed to fail. */
  public static String thrown(Callable<?> action) {
    try {
      return "nothing thrown, returned " + action.call();
    } catch (Throwable e) {
      return reason(e);
    }
  }

  public static String reason(Throwable e) {
    while (e.getCause() != null && e.getCause() != e) e = e.getCause();
    return e.getClass().getSimpleName() + ": " + oneLine(String.valueOf(e.getMessage()));
  }

  static String oneLine(String s) {
    s = s.replaceAll("\\s+", " ").replace('|', '/').strip();
    return s.length() > 220 ? s.substring(0, 220) + "..." : s;
  }
}
