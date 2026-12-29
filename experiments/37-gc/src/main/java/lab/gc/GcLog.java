package lab.gc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads a log written with -Xlog:gc*,safepoint:file=...:uptimemillis,tags. A pause is a line that
 * starts with "Pause" and ends with a duration, for every collector and both JDKs. Concurrent
 * phases are not pauses.
 */
record GcLog(List<Line> lines) {
  record Line(long at, String text, double ms) {}

  record Sum(int count, double total, double max) {
    @Override
    public String toString() {
      return "%d, %.2f ms, longest %.2f ms".formatted(count, total, max);
    }
  }

  private static final Pattern LINE = Pattern.compile("\\[(\\d+)ms]\\[[^]]*]\\s*(.*)");
  // GC(12), then in ZGC "y:" (young) or "O:" (old)
  private static final Pattern PREFIX = Pattern.compile("^(GC\\(\\d+\\)\\s+)?([yYO]:\\s+)?");
  private static final Pattern DURATION = Pattern.compile("(\\d+[.,]\\d+)(ms|s)$");

  static GcLog read(Path file) throws Exception {
    return new GcLog(
        Files.readAllLines(file).stream()
            .map(LINE::matcher)
            .filter(m -> m.matches())
            .map(m -> {
              var text = PREFIX.matcher(m.group(2).strip()).replaceFirst("");
              var d = DURATION.matcher(text);
              double ms = d.find() ? Double.parseDouble(d.group(1).replace(',', '.')) : -1;
              return new Line(
                  Long.parseLong(m.group(1)),
                  text,
                  ms >= 0 && d.group(2).equals("s") ? ms * 1000 : ms);
            })
            .toList());
  }

  GcLog between(long from, long to) {
    return new GcLog(lines.stream().filter(l -> l.at >= from && l.at <= to).toList());
  }

  /** Lines with a duration whose text matches. */
  Sum sum(String regex) {
    var p = Pattern.compile(regex);
    var found = lines.stream().filter(l -> l.ms >= 0 && p.matcher(l.text).find()).toList();
    return new Sum(
        found.size(),
        found.stream().mapToDouble(Line::ms).sum(),
        found.stream().mapToDouble(Line::ms).max().orElse(0));
  }

  /**
   * Shenandoah slows threads down that allocate too fast. After every cycle the log has the time
   * spent that way in microseconds, added up over the threads that are alive now: it falls when
   * threads end. Our workers live exactly as long as one window, so its last value is their total
   * up to the last cycle. In ms.
   */
  double pacing() {
    var p = Pattern.compile("^Pacing\\s+(\\d+) us");
    double last = 0;
    for (var l : lines) {
      var m = p.matcher(l.text);
      if (m.find()) last = Double.parseDouble(m.group(1)) / 1000;
    }
    return last;
  }

  Sum pauses() {
    return sum("^Pause");
  }

  long count(String regex) {
    var p = Pattern.compile(regex);
    return lines.stream().filter(l -> p.matcher(l.text).find()).count();
  }
}
