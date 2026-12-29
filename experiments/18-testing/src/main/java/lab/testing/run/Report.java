package lab.testing.run;

import java.util.Arrays;
import java.util.concurrent.Callable;
import org.springframework.core.NestedExceptionUtils;

/** What test classes tell the parent process. Lines starting with "@ " are read by the parent. */
public class Report {
  public interface Body {
    void run() throws Exception;
  }

  static void line(String s) {
    System.out.println("@ " + s.replace('\n', ' '));
  }

  public static void outcome(String what, Callable<Object> body) {
    try {
      line(what + ": " + body.call());
    } catch (Throwable e) {
      var root = NestedExceptionUtils.getMostSpecificCause(e);
      line(
          what
              + ": throws "
              + e.getClass().getSimpleName()
              + ", cause "
              + root.getClass().getSimpleName()
              + ": "
              + root.getMessage());
    }
  }

  /** Median of the last 200 of 600 requests, in microseconds, and how long all of them took. */
  public static void perRequest(Body body) throws Exception {
    var us = new double[200];
    long start = System.nanoTime();
    for (int i = -400; i < us.length; i++) {
      long t = System.nanoTime();
      body.run();
      if (i >= 0) us[i] = (System.nanoTime() - t) / 1e3;
    }
    long loop = (System.nanoTime() - start) / 1_000_000;
    Arrays.sort(us);
    line("request " + Math.round(us[us.length / 2]));
    line("loop " + loop);
  }
}
