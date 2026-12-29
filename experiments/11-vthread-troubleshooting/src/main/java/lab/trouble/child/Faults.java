package lab.trouble.child;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import javax.management.ObjectName;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Threshold;

/**
 * A process with one fault. Prints "ready", then answers questions on stdin until stdin is closed.
 * Runs on JDK 21 as well.
 */
class Faults {
  static final class Fare {}

  static final class Seat {}

  static final Fare fare = new Fare();
  static final Seat seat = new Seat();
  static final ReentrantLock fareLock = new ReentrantLock(), seatLock = new ReentrantLock();
  static final Semaphore permits = new Semaphore(10);
  static volatile int sink;

  public static void main(String[] args) throws Exception {
    boolean virtual = !args[1].equals("platform");
    switch (args[0]) {
      case "states" -> states();
      case "deadlock" -> deadlock(args[1], args[2].equals("lock"));
      case "wait-ends" -> waitEnds(virtual, args[2].equals("lock"));
      case "leak" -> traffic(virtual, 40, i -> leak(i), 1500);
      case "lost-permits" -> traffic(virtual, 20, i -> lostPermits(i), 2500);
      case "saturated" -> {
        burst(virtual, 100);
        traffic(virtual, 20, i -> saturated(), 1500);
      }
      case "started" -> started();
      case "busy" -> busy();
    }
    System.out.println("ready");
    for (int c; (c = System.in.read()) != -1; ) {
      if (c == 'd')
        System.out.println(
            java.util.Arrays.toString(ManagementFactory.getThreadMXBean().findDeadlockedThreads()));
      if (c == 's') System.out.println(scheduler());
    }
    System.exit(0);
  }

  // --- deadlock

  static void deadlock(String kind, boolean lock) throws Exception {
    var both = new CountDownLatch(2);
    Runnable one = lock ? () -> fareThenSeatLock(both) : () -> fareThenSeat(both);
    Runnable two = lock ? () -> seatThenFareLock(both) : () -> seatThenFare(both);
    var a = factory(!kind.equals("platform"), "order-").newThread(one);
    var b = factory(kind.equals("virtual"), "refund-").newThread(two);
    a.start();
    b.start();
    var stuck = lock ? Thread.State.WAITING : Thread.State.BLOCKED;
    both.await();
    while (a.getState() != stuck || b.getState() != stuck) Thread.sleep(10);
  }

  static void fareThenSeat(CountDownLatch both) {
    synchronized (fare) {
      meet(both);
      synchronized (seat) {
        sink++;
      }
    }
  }

  static void seatThenFare(CountDownLatch both) {
    synchronized (seat) {
      meet(both);
      synchronized (fare) {
        sink++;
      }
    }
  }

  static void fareThenSeatLock(CountDownLatch both) {
    fareLock.lock();
    meet(both);
    seatLock.lock();
  }

  static void seatThenFareLock(CountDownLatch both) {
    seatLock.lock();
    meet(both);
    fareLock.lock();
  }

  /** Both have their first lock before anybody asks for the second. */
  static void meet(CountDownLatch both) {
    both.countDown();
    try {
      both.await();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The same kind of waiting, but five threads wait and it is over after a second. */
  static void waitEnds(boolean virtual, boolean lock) throws Exception {
    var held = new CountDownLatch(1);
    factory(virtual, "holder-")
        .newThread(() -> {
          if (lock) {
            fareLock.lock();
            held.countDown();
            sleep(1000);
            fareLock.unlock();
          } else
            synchronized (fare) {
              held.countDown();
              sleep(1000);
            }
        })
        .start();
    held.await();
    var waiters = factory(virtual, "waiter-");
    var done = new CountDownLatch(5);
    for (int i = 0; i < 5; i++)
      waiters
          .newThread(() -> {
            if (lock) {
              fareLock.lock();
              fareLock.unlock();
            } else
              synchronized (fare) {
                sink++;
              }
            done.countDown();
          })
          .start();
    done.await();
  }

  // --- piling up

  static void traffic(
      boolean virtual, int perSecond, java.util.function.IntConsumer request, long warmUp)
      throws Exception {
    Executor executor = Executors.newThreadPerTaskExecutor(factory(virtual, "request-"));
    Thread.ofPlatform()
        .name("traffic")
        .daemon()
        .start(() -> {
          for (int i = 0; ; i++) {
            int n = i;
            executor.execute(() -> request.accept(n));
            sleep(1000 / perSecond);
          }
        });
    Thread.sleep(warmUp);
  }

  static void burst(boolean virtual, int n) {
    for (int i = 0; i < n; i++) factory(virtual, "early-").newThread(Faults::saturated).start();
  }

  /** Every fourth answer never comes, and nobody set a timeout. */
  static void leak(int i) {
    var answer = new CompletableFuture<String>();
    if (i % 4 != 0) answer.completeOnTimeout("ok", 100, TimeUnit.MILLISECONDS);
    waitForAnswer(answer);
  }

  static void waitForAnswer(CompletableFuture<String> answer) {
    answer.join();
  }

  static void saturated() {
    var wait = new PermitWait();
    wait.begin();
    waitForPermit();
    wait.commit();
    try {
      callDownstream();
    } finally {
      permits.release();
    }
  }

  /** Every third call fails, and the failure skips the release. */
  static void lostPermits(int i) {
    waitForPermit();
    sleep(50);
    if (i % 3 == 0) return;
    permits.release();
  }

  /** An event of our own, for the wait that JFR may not show. */
  @Name("lab.PermitWait")
  @Threshold("20 ms")
  static class PermitWait extends Event {}

  static void waitForPermit() {
    permits.acquireUninterruptibly();
  }

  static void callDownstream() {
    sleep(500);
  }

  // --- for the tools themselves

  /**
   * The same locks held at two depths, once on a carrier and once without one, plus a thread that
   * only sleeps.
   */
  static void states() throws Exception {
    var in = new CountDownLatch(2);
    Thread.ofVirtual()
        .name("spinning")
        .start(() -> {
          synchronized (new Fare()) {
            inner(() -> {
              in.countDown();
              spin();
            });
          }
        });
    Thread.ofVirtual()
        .name("sleeping")
        .start(() -> {
          synchronized (new Fare()) {
            inner(() -> {
              in.countDown();
              sleep(1_000_000);
            });
          }
        });
    Thread.ofVirtual().name("sleeping-no-lock").start(() -> sleep(1_000_000));
    in.await();
    Thread.sleep(300);
  }

  static void inner(Runnable r) {
    synchronized (new Seat()) {
      r.run();
    }
  }

  static void started() throws Exception {
    Runnable r = () -> sleep(1_000_000);
    for (int i = 0; i < 5; i++) Thread.startVirtualThread(r);
    for (int i = 0; i < 3; i++) Thread.ofVirtual().name("direct-" + i).start(r);
    var unnamed = Executors.newVirtualThreadPerTaskExecutor();
    var named = Executors.newThreadPerTaskExecutor(factory(true, "supplier-"));
    for (int i = 0; i < 4; i++) {
      unnamed.execute(r);
      named.execute(r);
    }
    KEEP = List.of(unnamed, named);
    Thread.sleep(300);
  }

  static Object KEEP;

  /** More work than carriers. */
  static void busy() throws Exception {
    for (int i = 0; i < 10; i++) Thread.ofVirtual().name("busy-" + i).start(Faults::spin);
    Thread.sleep(500);
  }

  static void spin() {
    while (true) sink++;
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  static ThreadFactory factory(boolean virtual, String prefix) {
    return virtual
        ? Thread.ofVirtual().name(prefix, 1).factory()
        : Thread.ofPlatform().daemon().name(prefix, 1).factory();
  }

  /** By name, because the interface VirtualThreadSchedulerMXBean is not in JDK 21. */
  static String scheduler() {
    try {
      var server = ManagementFactory.getPlatformMBeanServer();
      var name = new ObjectName("jdk.management:type=VirtualThreadScheduler");
      var s = new StringBuilder();
      for (var a :
          List.of(
              "Parallelism", "PoolSize", "MountedVirtualThreadCount", "QueuedVirtualThreadCount"))
        s.append(a).append('=').append(server.getAttribute(name, a)).append(' ');
      return s.toString();
    } catch (Exception e) {
      return e.toString();
    }
  }
}
