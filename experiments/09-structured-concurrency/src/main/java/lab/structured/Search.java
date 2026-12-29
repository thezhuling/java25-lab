package lab.structured;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One quote search: a few simulated suppliers that start together, and counters for what becomes of
 * them.
 */
class Search {
  static class SupplierDown extends RuntimeException {
    SupplierDown(String message) {
      super(message);
    }
  }

  interface Caller {
    Object call(List<Callable<String>> suppliers) throws Exception;
  }

  private record Supplier(String name, int ms, boolean fails, boolean stubborn) {}

  private final List<Supplier> suppliers = new ArrayList<>();
  private final AtomicInteger running = new AtomicInteger(),
      finished = new AtomicInteger(),
      interrupted = new AtomicInteger();
  private final List<String> marks = new ArrayList<>();
  private CyclicBarrier together;
  private long t0;

  Search ok(String name, int ms) {
    suppliers.add(new Supplier(name, ms, false, false));
    return this;
  }

  Search down(String name, int ms) {
    suppliers.add(new Supplier(name, ms, true, false));
    return this;
  }

  /** Ignores interrupts, like a call that blocks somewhere the JDK cannot interrupt. */
  Search stubborn(String name, int ms) {
    suppliers.add(new Supplier(name, ms, false, true));
    return this;
  }

  /** The story of this lesson. */
  static Search failingFirst() {
    return new Search().down("alpha", 100).ok("beta", 500).ok("gamma", 900);
  }

  static Search failingLast() {
    return new Search().ok("beta", 500).ok("gamma", 900).down("alpha", 100);
  }

  private String run(Supplier s) throws InterruptedException {
    running.incrementAndGet();
    try {
      try {
        together.await();
      } catch (java.util.concurrent.BrokenBarrierException e) {
        throw new IllegalStateException(e);
      }
      if (s.stubborn) sleepNoMatterWhat(s.ms);
      else Thread.sleep(s.ms);
      if (s.fails) throw new SupplierDown(s.name + " is down");
      finished.incrementAndGet();
      return s.name;
    } catch (InterruptedException e) {
      interrupted.incrementAndGet();
      throw e;
    } finally {
      running.decrementAndGet();
    }
  }

  private static void sleepNoMatterWhat(int ms) {
    long end = System.nanoTime() + ms * 1_000_000L;
    for (long left; (left = end - System.nanoTime()) > 0; ) {
      try {
        Thread.sleep(left / 1_000_000 + 1);
      } catch (InterruptedException ignored) {
      }
    }
  }

  private long ms() {
    return (System.nanoTime() - t0) / 1_000_000;
  }

  /** Remember how things look at a moment inside the caller's block. */
  void mark(String moment) {
    marks.add("%s at %d ms, running %d".formatted(moment, ms(), running.get()));
  }

  /**
   * Run the caller, look at the tasks the moment it gets its answer, then wait for the leftovers.
   */
  void report(String what, Caller caller) throws InterruptedException {
    together = new CyclicBarrier(suppliers.size());
    List<Callable<String>> calls = new ArrayList<>();
    for (var s : suppliers) calls.add(() -> run(s));
    t0 = System.nanoTime();
    String answer;
    try {
      answer = "returns " + caller.call(calls);
    } catch (Exception e) {
      answer = describe(e);
    }
    long ms = ms();
    int left = running.get();
    while (running.get() > 0) Thread.sleep(5);
    System.out.printf(
        "%-58s caller knows at %4d ms, still running %d | in the end: ran to completion %d,"
            + " interrupted %d%n",
        what, ms, left, finished.get(), interrupted.get());
    System.out.println("      " + answer);
    for (var m : marks) System.out.println("      inside the block: " + m);
  }

  static String describe(Throwable e) {
    var name = e.getClass().getName().replaceAll(".*\\.", "").replace('$', '.');
    return e.getCause() == null
        ? name + ": " + e.getMessage()
        : name + ", cause " + describe(e.getCause());
  }
}
