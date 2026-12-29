package lab.pinning.child;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

/**
 * Virtual thread A blocks in one particular way, then virtual thread B is started. The scheduler
 * has one carrier. B starts at once: A gave the carrier back. B starts when A is done: A kept it.
 * Results start with "R ".
 */
public class Blocking {
  static final CountDownLatch A_RUNS = new CountDownLatch(1);
  static final CountDownLatch HELD = new CountDownLatch(1);
  static int blockMs;

  public static void main(String[] a) throws Exception {
    blockMs = Integer.parseInt(a[1]);
    Runnable block = prepare(a[0]);
    Thread.startVirtualThread(() -> {}).join(); // the scheduler exists from here on

    try (var recording = new Recording()) {
      recording
          .enable("jdk.VirtualThreadPinned")
          .withThreshold(Duration.ofMillis(20))
          .withStackTrace();
      recording.start();

      var threadA =
          Thread.ofVirtual()
              .name("A")
              .start(() -> {
                A_RUNS.countDown();
                block.run();
              });
      A_RUNS.await();
      Thread.sleep(50); // A is blocked by now
      var delay = new long[1];
      long t = System.nanoTime();
      Thread.ofVirtual().name("B").start(() -> delay[0] = System.nanoTime() - t).join();
      threadA.join();
      System.out.println("R delay " + delay[0] / 1_000_000);

      recording.stop();
      print(recording);
    }
  }

  static void print(Recording recording) throws IOException {
    var file = Files.createTempFile("pinning", ".jfr");
    try {
      recording.dump(file);
      for (var e : RecordingFile.readAllEvents(file)) {
        boolean fields = e.hasField("pinnedReason"); // since JDK 24
        System.out.printf(
            "R event %d ms%s%n",
            e.getDuration().toMillis(),
            fields
                ? ", " + e.getString("blockingOperation") + ", " + e.getString("pinnedReason")
                : "");
      }
    } finally {
      Files.delete(file);
    }
  }

  static Runnable prepare(String name) throws Exception {
    var lock = new Object();
    switch (name) {
      case "sleep":
        return Blocking::sleep;
      case "sleep-in-synchronized":
        return () -> {
          synchronized (lock) {
            sleep();
          }
        };
      case "sleep-in-reentrantlock":
        return () -> {
          var l = new ReentrantLock();
          l.lock();
          try {
            sleep();
          } finally {
            l.unlock();
          }
        };
      case "enter-synchronized":
        holder(() -> {
          synchronized (lock) {
            hold();
          }
        });
        return () -> {
          synchronized (lock) {
            lock.hashCode();
          }
        };
      case "object-wait":
        return () -> {
          synchronized (lock) {
            try {
              lock.wait(blockMs);
            } catch (InterruptedException e) {
              throw new IllegalStateException(e);
            }
          }
        };
      case "class-initializer":
        return () -> SleepsInInitializer.touch();
      case "wait-for-initializer":
        holder(() -> HoldsInInitializer.touch());
        return () -> HoldsInInitializer.touch();
      case "class-loading":
        return (Runnable)
            new SlowLoader()
                .loadClass(Linker.class.getName())
                .getDeclaredConstructor()
                .newInstance();
      case "native-callback": // needs JDK 22, so it is compiled separately
        return (Runnable)
            Class.forName("lab.pinning.NativeCallback")
                .getDeclaredConstructor(int.class)
                .newInstance(blockMs);
      default:
        throw new IllegalArgumentException(name);
    }
  }

  static void sleep() {
    try {
      Thread.sleep(blockMs);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  // --- somebody else, always a platform thread, is first

  static void holder(Runnable r) throws InterruptedException {
    Thread.ofPlatform().start(r);
    HELD.await();
  }

  static void hold() {
    HELD.countDown();
    try {
      A_RUNS.await();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    sleep();
  }

  // --- classes

  static class SleepsInInitializer {
    static {
      sleep();
    }

    static void touch() {}
  }

  static class HoldsInInitializer {
    static {
      hold();
    }

    static void touch() {}
  }

  /** Its first use of Target makes the JVM call SlowLoader. */
  public static class Linker implements Runnable {
    @Override
    public void run() {
      new Target();
    }
  }

  public static class Target {}

  static class SlowLoader extends ClassLoader {
    static {
      registerAsParallelCapable();
    } // like URLClassLoader and the loader of a Spring Boot jar

    SlowLoader() {
      super(Blocking.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (!name.equals(Linker.class.getName()) && !name.equals(Target.class.getName()))
        return super.loadClass(name, resolve);
      var loaded = findLoadedClass(name);
      if (loaded != null) return loaded;
      if (name.equals(Target.class.getName())) sleep(); // stands for a slow disk or network
      try (var in = getResourceAsStream(name.replace('.', '/') + ".class")) {
        byte[] b = in.readAllBytes();
        return defineClass(name, b, 0, b.length);
      } catch (IOException e) {
        throw new ClassNotFoundException(name, e);
      }
    }
  }
}
