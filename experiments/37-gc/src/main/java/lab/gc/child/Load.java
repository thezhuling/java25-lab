package lab.gc.child;

import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * The measured program, compiled for Java 11 so that JDK 11 and 25 run the same bytes. A cache that
 * stays alive and is updated all the time, plus short-lived objects for every request. Answers are
 * the stdout lines "R key=value ...", the parent answers with one line when the next step may
 * start.
 */
public class Load {
  static final int WORKERS = 16;

  static final class Offer {
    final String flight;
    final String carrier;
    final int cents;
    final long expires;

    Offer(String flight, String carrier, int cents, long expires) {
      this.flight = flight;
      this.carrier = carrier;
      this.cents = cents;
      this.expires = expires;
    }
  }

  static final class Entry {
    final String route;
    final Offer[] offers;

    Entry(String route, Offer[] offers) {
      this.route = route;
      this.offers = offers;
    }
  }

  static final String[] CARRIERS = {"XA", "XB", "XG", "XH"};

  static volatile ConcurrentHashMap<Integer, Entry> cache;
  static volatile long sink;
  static volatile String oom;

  /** How long after the planned time a request started: the timer, a pause, or no free worker. */
  static long[] late;

  static int entries;
  static int updates;
  static int copies;

  static Entry entry(long seed) {
    var offers = new Offer[8];
    for (int i = 0; i < offers.length; i++) {
      long n = seed * 31 + i;
      offers[i] =
          new Offer(
              CARRIERS[i & 3] + (1000 + (n & 0xFFF)), CARRIERS[i & 3], (int) (n & 0xFFFFF), n);
    }
    return new Entry("route-" + (seed & 0xFFFFFF), offers);
  }

  /** Like a search: read from the cache, copy, sort, write an answer, replace some entries. */
  static long request(long ticket) {
    var map = cache;
    if (map == null) return 0;
    long random = ticket * 0x9E3779B97F4A7C15L, sum = 0;
    for (int c = 0; c < copies; c++) {
      List<Offer> found = new ArrayList<>();
      for (int i = 0; i < 6; i++) {
        random = random * 6364136223846793005L + 1442695040888963407L;
        var e = map.get((int) ((random >>> 33) % entries));
        for (var o : e.offers) found.add(new Offer(o.flight, o.carrier, o.cents + c, o.expires));
      }
      found.sort((a, b) -> Integer.compare(a.cents, b.cents));
      var text = new StringBuilder();
      for (var o : found)
        text.append("{\"flight\":\"")
            .append(o.flight)
            .append("\",\"cents\":")
            .append(o.cents)
            .append("},");
      for (byte b : text.toString().getBytes(StandardCharsets.UTF_8)) sum += b;
    }
    for (int i = 0; i < updates; i++) {
      random = random * 6364136223846793005L + 1442695040888963407L;
      map.put((int) ((random >>> 33) % entries), entry(random >>> 20));
    }
    return sum;
  }

  interface Step {
    void run() throws Exception;
  }

  static void workers(int n, Step step) throws InterruptedException {
    var threads = new Thread[n];
    for (int t = 0; t < n; t++) {
      threads[t] =
          new Thread(() -> {
            try {
              step.run();
            } catch (OutOfMemoryError e) {
              if (oom == null) oom = String.valueOf(e.getMessage()).replace(' ', '_');
              cache = null; // makes room, otherwise nobody could report it
            } catch (Exception e) {
              e.printStackTrace();
            }
          });
      threads[t].start();
    }
    for (var t : threads) t.join();
  }

  /** Latencies in ns, counted from the planned time. Negative: never finished, waited so long. */
  static long[] open(int rate, double seconds) throws InterruptedException {
    int total = (int) (rate * seconds);
    late = new long[total];
    var latency = new long[total];
    var next = new AtomicLong();
    long interval = 1_000_000_000L / rate, start = System.nanoTime() + 5_000_000;
    long giveUp = start + total * interval + 1_000_000_000L;
    workers(
        WORKERS,
        () -> {
          long sum = 0;
          for (long i; oom == null && (i = next.getAndIncrement()) < total; ) {
            long planned = start + i * interval;
            for (long wait; (wait = planned - System.nanoTime()) > 0; )
              LockSupport.parkNanos(
                  wait < 50_000 ? wait : wait * 3 / 4); // macOS wakes up late, in proportion
            late[(int) i] = System.nanoTime() - planned;
            if (System.nanoTime() > giveUp) break;
            sum += request(i);
            if (oom == null) latency[(int) i] = System.nanoTime() - planned;
          }
          sink = sum;
        });
    long now = System.nanoTime();
    for (int i = 0; i < total; i++)
      if (latency[i] == 0) latency[i] = -Math.max(1, now - (start + i * interval));
    return latency;
  }

  static double closed(int threads, double seconds) throws InterruptedException {
    var done = new AtomicLong();
    long start = System.nanoTime(), end = start + (long) (seconds * 1e9);
    workers(
        threads,
        () -> {
          long sum = 0, n = 0, id = Thread.currentThread().getId() << 32;
          while (oom == null && System.nanoTime() < end) {
            sum += request(id + n);
            n++;
          }
          done.addAndGet(n);
          sink = sum;
        });
    return done.get() / ((System.nanoTime() - start) / 1e9);
  }

  /** What the JVM made of -Xmx. */
  static long heapMb() {
    var bean =
        ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
    return Long.parseLong(bean.getVMOption("MaxHeapSize").getValue()) >> 20;
  }

  static long uptime() {
    return ManagementFactory.getRuntimeMXBean().getUptime();
  }

  static String beans() {
    var all = new StringBuilder();
    for (var b : ManagementFactory.getGarbageCollectorMXBeans())
      all.append(all.length() == 0 ? "" : ";")
          .append(b.getName().replace(' ', '_'))
          .append(':')
          .append(b.getCollectionCount())
          .append(':')
          .append(b.getCollectionTime());
    return all.toString();
  }

  /** Arguments: rate entries updates copies warmSeconds seconds closedSeconds */
  public static void main(String[] args) throws Exception {
    int rate = Integer.parseInt(args[0]);
    entries = Integer.parseInt(args[1]);
    updates = Integer.parseInt(args[2]);
    copies = Integer.parseInt(args[3]);
    double warm = Double.parseDouble(args[4]), seconds = Double.parseDouble(args[5]);
    double closed = Double.parseDouble(args[6]);
    var in = new Scanner(System.in);
    var os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    try {
      var map = new ConcurrentHashMap<Integer, Entry>(entries * 2);
      cache = map;
      for (int i = 0; i < entries; i++) map.put(i, entry(i));
    } catch (OutOfMemoryError e) {
      cache = null;
      System.out.println("R stage=filling oom=" + String.valueOf(e.getMessage()).replace(' ', '_'));
      return;
    }
    open(rate, warm);
    if (oom != null) {
      System.out.println("R stage=warm-up oom=" + oom + " at=" + uptime());
      return;
    }
    long id = Thread.currentThread().getId(), bytes = threads.getThreadAllocatedBytes(id);
    for (int i = 0; i < 200; i++) sink = request(i);
    bytes = (threads.getThreadAllocatedBytes(id) - bytes) / 200;

    var before = beans();
    long from = uptime(), cpu = os.getProcessCpuTime();
    var latency = open(rate, seconds);
    cpu = os.getProcessCpuTime() - cpu;
    long to = uptime();
    var after = beans();
    if (oom != null) System.out.println("R stage=measuring oom=" + oom + " at=" + to);
    if (oom != null) return;

    int unfinished = 0;
    for (int i = 0; i < latency.length; i++)
      if (latency[i] < 0) {
        unfinished++;
        latency[i] = -latency[i];
      }
    Arrays.sort(latency);
    Arrays.sort(late);
    System.out.println(
        "R from="
            + from
            + " to="
            + to
            + " heap="
            + heapMb()
            + " cpu="
            + cpu / 1_000_000
            + " bytes="
            + bytes
            + " total="
            + latency.length
            + " unfinished="
            + unfinished
            + " p50="
            + at(latency, 0.5)
            + " p99="
            + at(latency, 0.99)
            + " p999="
            + at(latency, 0.999)
            + " max="
            + latency[latency.length - 1]
            + " late50="
            + at(late, 0.5)
            + " late99="
            + at(late, 0.99)
            + " before="
            + before
            + " after="
            + after);
    in.nextLine();
    from = uptime();
    double max = closed > 0 ? closed(Runtime.getRuntime().availableProcessors(), closed) : 0;
    System.out.println(
        "R perSecond="
            + (long) max
            + " from="
            + from
            + " to="
            + uptime()
            + (oom == null ? "" : " oom=" + oom));
    in.nextLine();
  }

  static long at(long[] sorted, double quantile) {
    return sorted[(int) Math.min(sorted.length - 1, Math.ceil(sorted.length * quantile) - 1)];
  }
}
