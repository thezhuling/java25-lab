package lab.ecosystem;

import static lab.ecosystem.Report.*;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

/** The library alone, without Spring. */
public class RedissonCore {
  static int counter;

  record Fare(String route, int price) {}

  public static void main(String[] args) throws Exception {
    var config = new Config();
    config.setLockWatchdogTimeout(3000);
    config.useSingleServer().setAddress("redis://127.0.0.1:" + System.getenv("REDIS_PORT"));
    var redisson = Redisson.create(config);
    try {
      var lock = redisson.getLock("lesson42:lock");
      need(
          "P9",
          "RLock, 200 virtual threads, counter++ under the lock",
          () -> count(() -> lock.lock(), () -> lock.unlock()),
          x -> x.equals(200));
      control(
          "P9",
          "the same without the lock loses updates",
          () -> count(() -> {}, () -> {}),
          x -> (int) x < 200);
      control(
          "P9",
          "locked in one virtual thread, unlocked in another",
          () -> {
            Thread.ofVirtual().start(() -> lock.lock(10, TimeUnit.SECONDS)).join();
            var result = new String[1];
            Thread.ofVirtual()
                .start(() ->
                    result[0] =
                        thrown(() -> {
                          lock.unlock();
                          return "ok";
                        }))
                .join();
            lock.forceUnlock();
            return result[0];
          },
          x -> x.toString().startsWith("IllegalMonitorStateException"));
      need(
          "P9",
          "held for 5 s in a virtual thread, watchdog timeout 3 s: still locked",
          () -> {
            var held = new boolean[1];
            Thread.ofVirtual()
                .start(() -> {
                  lock.lock();
                  sleep(5000);
                  held[0] = lock.isLocked() && lock.isHeldByCurrentThread();
                  lock.unlock();
                })
                .join();
            return held[0];
          },
          x -> x.equals(true));
      need("P9", "RMap with a record as the value, default codec", () -> map(redisson), x -> true);
    } finally {
      redisson.shutdown();
    }
  }

  private static Object map(RedissonClient redisson) {
    var map = redisson.<String, Fare>getMap("lesson42:fares");
    map.put("HKG-TPE", new Fare("HKG-TPE", 980));
    map.expire(Duration.ofMinutes(1));
    var fare = map.get("HKG-TPE");
    if (!new Fare("HKG-TPE", 980).equals(fare)) throw new IllegalStateException("got " + fare);
    return fare;
  }

  private static int count(Runnable before, Runnable after) {
    counter = 0;
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 200; i++)
        executor.submit(() -> {
          before.run();
          try {
            var read = counter;
            sleep(1);
            counter = read + 1;
          } finally {
            after.run();
          }
        });
    }
    return counter;
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
