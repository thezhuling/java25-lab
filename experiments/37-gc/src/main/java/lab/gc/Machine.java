package lab.gc;

import java.nio.file.Path;
import java.util.regex.Pattern;

/** What the operating system says. Missing tools give -1. */
class Machine {
  static String run(String... command) {
    try {
      var p = new ProcessBuilder(command).redirectErrorStream(true).start();
      p.getOutputStream().close();
      var out = new String(p.getInputStream().readAllBytes()).strip();
      p.waitFor();
      return out;
    } catch (Exception e) {
      return "";
    }
  }

  private static double number(String regex, String text) {
    var m = Pattern.compile(regex).matcher(text);
    return m.find() ? Double.parseDouble(m.group(1)) : -1;
  }

  static double swapUsedMb() {
    return number("used = ([\\d.]+)M", run("/usr/sbin/sysctl", "vm.swapusage"));
  }

  /** Pages written to and read from the swap file since boot, all processes. */
  static long[] swapPages() {
    var out = run("/usr/bin/vm_stat");
    return new long[] {
      (long) number("Swapouts:\\s+(\\d+)", out), (long) number("Swapins:\\s+(\\d+)", out)
    };
  }

  static String load() {
    return run("/usr/sbin/sysctl", "-n", "vm.loadavg");
  }

  static long rssMb(long pid) {
    var out = run("/bin/ps", "-o", "rss=", "-p", "" + pid);
    return out.matches("\\d+") ? Long.parseLong(out) / 1024 : -1;
  }

  /** Counts compressed and swapped pages too, ps does not. macOS only. */
  static double footprintMb(long pid) {
    var out = run("/usr/bin/footprint", "--noCategories", "-f", "bytes", "-p", "" + pid);
    double bytes = number("Footprint: (\\d+) B", out);
    return bytes < 0 ? -1 : bytes / 1024 / 1024;
  }

  /** Committed KB: the collector's own structures, and everything outside the Java heap. */
  static long[] nativeKb(Path jdk, long pid) {
    var out = run(jdk.resolve("bin/jcmd").toString(), "" + pid, "VM.native_memory", "summary");
    double gc = number(" GC \\(reserved=\\d+KB, committed=(\\d+)KB", out);
    double total = number("Total: reserved=\\d+KB, committed=(\\d+)KB", out);
    double heap = number("Java Heap \\(reserved=\\d+KB, committed=(\\d+)KB", out);
    return gc < 0 || total < 0 || heap < 0 ? null : new long[] {(long) gc, (long) (total - heap)};
  }

  static long liveBytes(Path jdk, long pid) {
    var out = run(jdk.resolve("bin/jcmd").toString(), "" + pid, "GC.class_histogram");
    return (long) number("Total\\s+\\d+\\s+(\\d+)", out);
  }
}
