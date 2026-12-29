package lab.data;

import java.util.Collections;
import java.util.List;

class Stats {
  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    int n = s.size();
    return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
  }

  static String text(List<Double> v) {
    return "median %.1f, range %.1f to %.1f   %s"
        .formatted(
            median(v),
            Collections.min(v),
            Collections.max(v),
            v.stream().map("%.1f"::formatted).toList());
  }

  static boolean overlap(List<Double> a, List<Double> b) {
    return Collections.max(a) >= Collections.min(b) && Collections.max(b) >= Collections.min(a);
  }

  static String compare(List<Double> a, List<Double> b) {
    return (overlap(a, b) ? "no difference, the ranges overlap" : "the ranges do not overlap")
        + " (ratio of the medians %.2f)".formatted(median(a) / median(b));
  }
}
