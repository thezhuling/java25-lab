package lab.vthreads;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import jdk.management.VirtualThreadSchedulerMXBean;

/** What one child JVM does. Results start with "R ". */
public class Task {
  static final AtomicLong SINK = new AtomicLong(); // keeps the JIT from dropping the computation

  interface Work {
    void run() throws Exception;
  }

  public static void main(String[] a) throws Exception {
    switch (a[0]) {
      case "time" ->
          time(a[1], Integer.parseInt(a[2]), Integer.parseInt(a[3]), a[4], Integer.parseInt(a[5]));
      case "hold" -> hold(a[1], Integer.parseInt(a[2]));
      case "limit" -> limit(Integer.parseInt(a[1]));
      case "mount" -> mount();
      case "one-carrier" -> oneCarrier();
      default -> throw new IllegalArgumentException(a[0]);
    }
  }

  static void result(String format, Object... args) {
    System.out.println("R " + format.formatted(args));
  }

  static ThreadFactory factory(String type) {
    return type.equals("virtual") ? Thread.ofVirtual().factory() : Thread.ofPlatform().factory();
  }

  // --- measurements

  /**
   * Platform and virtual use the same executor class, only the factory differs. pool 0 means one
   * thread per task.
   */
  static void time(String type, int pool, int tasks, String work, int waitMs) throws Exception {
    boolean cpu = work.equals("cpu");
    for (int i = 0; i < 5; i++) {
      if (cpu) runAll(type, pool, 20, Task::compute);
      else runAll(type, pool, 500, () -> Thread.sleep(5));
    }
    if (cpu) {
      long t = System.nanoTime();
      compute();
      double alone = (System.nanoTime() - t) / 1e6;
      result(
          "in theory: one task alone takes %.1f ms, so at least %.0f ms on %d cores",
          alone,
          alone * tasks / Runtime.getRuntime().availableProcessors(),
          Runtime.getRuntime().availableProcessors());
    }
    System.gc();
    result("ms %.1f", runAll(type, pool, tasks, cpu ? Task::compute : () -> Thread.sleep(waitMs)));
  }

  /** From the first submit until the last task is done and all threads are gone. */
  static double runAll(String type, int pool, int tasks, Work work) {
    long t = System.nanoTime();
    try (ExecutorService e =
        pool == 0
            ? Executors.newThreadPerTaskExecutor(factory(type))
            : Executors.newFixedThreadPool(pool, factory(type))) {
      for (int i = 0; i < tasks; i++)
        e.submit(() -> {
          work.run();
          return null;
        });
    }
    return (System.nanoTime() - t) / 1e6;
  }

  /** A fixed amount of work, not a fixed time. */
  static void compute() {
    long x = 88172645463325252L;
    for (int i = 0; i < 20_000_000; i++) {
      x ^= x << 13;
      x ^= x >>> 7;
      x ^= x << 17;
    }
    SINK.addAndGet(x);
  }

  /**
   * Report the live heap, wait for the parent to look at the process, start the threads, report
   * again.
   */
  static void hold(String type, int count) throws Exception {
    result("%s", liveHeapMb());
    System.in.read();
    var arrived = new CountDownLatch(count);
    var release = new CountDownLatch(1);
    var threads = new ArrayList<Thread>(count);
    var f = factory(type);
    for (int i = 0; i < count; i++) {
      var t =
          f.newThread(() -> {
            arrived.countDown();
            await(release);
          });
      t.start();
      threads.add(t);
    }
    arrived.await();
    Thread.sleep(100); // the last ones still have to reach the latch
    result("%s", liveHeapMb());
    System.in.read();
    release.countDown();
    for (var t : threads) t.join();
  }

  static double liveHeapMb() {
    System.gc();
    return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576.0;
  }

  /** Start platform threads until the system refuses, then let all of them go at once. */
  static void limit(int target) {
    var release = new CountDownLatch(1);
    int n = 0;
    try {
      for (; n < target; n++) Thread.ofPlatform().daemon().start(() -> await(release));
      result("started all %d platform threads", n);
    } catch (OutOfMemoryError e) {
      release.countDown();
      var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
      result("wanted %d platform threads, number %d failed: %s", target, n + 1, e);
      result("heap at that moment: %d MB used of %d MB", heap.getUsed() >> 20, heap.getMax() >> 20);
    }
  }

  static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  // --- mounting

  static final VirtualThreadSchedulerMXBean SCHEDULER =
      ManagementFactory.getPlatformMXBean(VirtualThreadSchedulerMXBean.class);

  /** There is no API for the carrier. toString happens to show it, its format is not specified. */
  static String carrier() {
    var s = Thread.currentThread().toString();
    return s.substring(s.indexOf('@') + 1);
  }

  static void mount() throws Exception {
    result("P9 parallelism of the scheduler by default: %d", SCHEDULER.getParallelism());

    watch("sleep", () -> Thread.sleep(200));
    result("P8 carriers after a sleep: %s", moved(100, () -> Thread.sleep(50)));

    try (var server = new ServerSocket(0, 200, InetAddress.getLoopbackAddress())) {
      var one = connect(server, 1);
      watch("socket read", () -> one.remove().getInputStream().read());
      var hundred = connect(server, 100);
      result(
          "P8 carriers after a socket read: %s",
          moved(100, () -> hundred.remove().getInputStream().read()));
    }
    result(
        "P8 platform threads that wake them up: %s",
        Thread.getAllStackTraces().keySet().stream()
            .map(Thread::getName)
            .filter(n -> n.contains("Poller") || n.contains("delayScheduler"))
            .sorted()
            .toList());
  }

  /**
   * One virtual thread seen from the inside before and after, and from the outside while it waits.
   */
  static void watch(String what, Work wait) throws Exception {
    var t =
        Thread.ofVirtual()
            .name(what)
            .start(() -> {
              var me = Thread.currentThread();
              result("P8 %-12s before  %s", what, me);
              run(wait);
              result(
                  "P8 %-12s after   %s   same Thread object: %s",
                  what, me, me == Thread.currentThread());
            });
    Thread.sleep(100);
    result(
        "P8 %-12s waiting %s   mounted threads: %d",
        what, t, SCHEDULER.getMountedVirtualThreadCount());
    result(
        "P8 %-12s stack   %s",
        what,
        String.join(
            " < ",
            Arrays.stream(t.getStackTrace())
                .map(f -> f.getClassName().replaceAll(".*\\.", "") + "." + f.getMethodName())
                .limit(9)
                .toList()));
    t.join();
  }

  /** How many of n virtual threads continue on another carrier after one wait. */
  static String moved(int n, Work wait) throws Exception {
    var moved = new AtomicInteger();
    var threads = new ArrayList<Thread>();
    for (int i = 0; i < n; i++)
      threads.add(
          Thread.startVirtualThread(() -> {
            var before = carrier();
            run(wait);
            if (!before.equals(carrier())) moved.incrementAndGet();
          }));
    Thread.sleep(25);
    int mounted = SCHEDULER.getMountedVirtualThreadCount();
    for (var t : threads) t.join();
    return "%d of %d moved; mounted while all wait: %d; carriers: %d"
        .formatted(moved.get(), n, mounted, SCHEDULER.getPoolSize());
  }

  static void run(Work w) {
    try {
      w.run();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * n open connections, so that the virtual thread waits once, in read. Each gets one byte 200 ms
   * later.
   */
  static Queue<Socket> connect(ServerSocket server, int n) throws Exception {
    var clients = new ConcurrentLinkedQueue<Socket>();
    var peers = new ArrayList<Socket>();
    for (int i = 0; i < n; i++) {
      clients.add(new Socket(server.getInetAddress(), server.getLocalPort()));
      peers.add(server.accept());
    }
    Thread.ofPlatform()
        .daemon()
        .start(() ->
            run(() -> {
              Thread.sleep(200);
              for (var p : peers) p.getOutputStream().write(1);
            }));
    return clients;
  }

  /** Started with -Djdk.virtualThreadScheduler.parallelism=1. */
  static void oneCarrier() throws Exception {
    var ms = new ArrayList<Long>();
    for (int i = 0; i < 3; i++)
      ms.add(Math.round(runAll("virtual", 0, 1000, () -> Thread.sleep(100))));
    result(
        "P9 parallelism %d: 1000 tasks that sleep 100 ms take %s ms (one after another: 100000 ms)",
        SCHEDULER.getParallelism(), ms);

    var spinning = new CountDownLatch(1);
    var spinner =
        Thread.startVirtualThread(() -> {
          spinning.countDown();
          for (long end = System.nanoTime() + 300_000_000; System.nanoTime() < end; )
            Thread.onSpinWait();
        });
    spinning.await();
    var delays = new long[2];
    long t0 = System.nanoTime();
    var others =
        List.of(
            Thread.ofVirtual().start(() -> delays[0] = System.nanoTime() - t0),
            Thread.ofPlatform().start(() -> delays[1] = System.nanoTime() - t0));
    for (var t : others) t.join();
    spinner.join();
    result(
        "P9 parallelism 1, one virtual thread computes for 300 ms: the next virtual thread starts"
            + " after %d ms, a platform thread after %d ms",
        delays[0] / 1_000_000, delays[1] / 1_000_000);
  }
}
