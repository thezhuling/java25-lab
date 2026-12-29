package lab.headers;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

/** Child JVM: nanoseconds per synchronized block, and native memory per full monitor. */
class Locks {
  static final int BLOCKS = 1 << 20, MANY = 1 << 10;
  static long counter;

  static void run() throws Exception {
    var plain = objects(1);
    var one = objects(1);
    var eight = objects(8);
    var many = objects(MANY);
    waiters(one);
    waiters(eight);
    waiters(many);
    for (int i = 0; i < 20; i++) {
      time(plain);
      time(one);
      time(eight);
      time(many);
    }
    double[] a = new double[15], b = new double[15], c = new double[15], d = new double[15];
    for (int i = 0; i < a.length; i++) {
      a[i] = time(plain);
      b[i] = time(one);
      c[i] = time(eight);
      d[i] = time(many);
    }
    long before = nmt();
    int n = 20_000;
    waiters(objects(n));
    System.out.printf(
        "R plain=%.2f one=%.2f eight=%.2f many=%.2f monitor=%d table=%s%n",
        median(a),
        median(b),
        median(c),
        median(d),
        (nmt() - before) / n,
        Jvm.on("UseObjectMonitorTable"));
    Runtime.getRuntime().halt(0);
  }

  static Object[] objects(int n) {
    var all = new Object[n];
    Arrays.setAll(all, _ -> new Object());
    return all;
  }

  /** A thread in wait() keeps the full monitor of an object alive, but does not hold the lock. */
  static void waiters(Object[] objects) throws InterruptedException {
    var ready = new CountDownLatch(objects.length);
    for (var o : objects)
      Thread.ofVirtual()
          .start(() -> {
            synchronized (o) {
              ready.countDown();
              try {
                o.wait();
              } catch (InterruptedException e) {
                /* end */
              }
            }
          });
    ready.await();
    Thread.sleep(50);
  }

  static double time(Object[] locks) {
    long t = System.nanoTime();
    for (int i = 0; i < BLOCKS; i++)
      synchronized (locks[i & locks.length - 1]) {
        counter++;
      }
    return (System.nanoTime() - t) / (double) BLOCKS;
  }

  static double median(double[] a) {
    Arrays.sort(a);
    return a[a.length / 2];
  }

  /** Bytes that native memory tracking books under monitors. */
  static long nmt() throws Exception {
    var text =
        new String(
            new ProcessBuilder(
                    Jvm.tool("jcmd"),
                    "" + ProcessHandle.current().pid(),
                    "VM.native_memory",
                    "summary",
                    "scale=b")
                .start()
                .getInputStream()
                .readAllBytes());
    var m =
        java.util.regex.Pattern.compile("Object Monitors \\(reserved=\\d+, committed=(\\d+)\\)")
            .matcher(text);
    if (!m.find()) throw new IllegalStateException(text);
    return Long.parseLong(m.group(1));
  }
}
