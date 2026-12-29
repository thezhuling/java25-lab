package lab.pools;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** One timed variant in one JVM. */
class Child {
  static final int CALLS = 400, WARM_UP_CALLS = 80, WARM_UPS = 3;

  static volatile Downstream downstream;

  static void run(String[] args) throws Exception {
    int shots = Integer.parseInt(args[2]);
    if (args[0].equals("compute")) compute(args[1], shots);
    else batch(args[1], shots, Arrays.copyOfRange(args, 3, args.length));
  }

  // --- 400 calls to the downstream

  static void batch(String kind, int shots, String[] properties) throws Exception {
    switch (kind) {
      case "fixed" -> with(Executors.newFixedThreadPool(40), null, shots);
      case "cached" -> with(Executors.newCachedThreadPool(), null, shots);
      case "virtual" -> with(Executors.newVirtualThreadPerTaskExecutor(), null, shots);
      case "semaphore" ->
          with(Executors.newVirtualThreadPerTaskExecutor(), new Semaphore(40), shots);
      default -> {
        try (var ctx =
            new SpringApplicationBuilder(App.class)
                .profiles(kind)
                .properties(properties)
                .properties("spring.main.banner-mode=off", "logging.level.root=warn")
                .run()) {
          if (kind.equals("limited")) {
            var bean = ctx.getBean(LimitedWorker.class);
            shoot(bean::call, shots);
          } else {
            var bean = ctx.getBean(Worker.class);
            shoot(bean::call, shots);
          }
        }
      }
    }
  }

  static void with(ExecutorService executor, Semaphore limit, int shots) throws Exception {
    try (executor) {
      shoot(
          () ->
              executor.submit(() -> {
                if (limit == null) {
                  downstream.call();
                  return;
                }
                limit.acquireUninterruptibly();
                try {
                  downstream.call();
                } finally {
                  limit.release();
                }
              }),
          shots);
    }
  }

  static void shoot(Callable<Future<?>> submit, int shots) throws Exception {
    for (int i = 0; i < WARM_UPS + shots; i++) {
      boolean warmUp = i < WARM_UPS;
      downstream = new Downstream();
      var futures = new ArrayList<Future<?>>();
      long t = System.nanoTime();
      for (int n = 0; n < (warmUp ? WARM_UP_CALLS : CALLS); n++) futures.add(submit.call());
      double submitted = ms(t);
      for (var f : futures)
        try {
          f.get();
        } catch (ExecutionException refused) {
          /* counted by the downstream */
        }
      var d = downstream;
      if (!warmUp)
        System.out.printf(
            "R %.1f %.1f %d %d %d %d %b%n",
            ms(t),
            submitted,
            d.max.get(),
            d.threads.size(),
            d.ok.get(),
            d.refused.get(),
            d.virtual);
    }
  }

  @Configuration
  @EnableAutoConfiguration
  @EnableAsync
  @EnableResilientMethods
  static class App {
    @Bean
    Worker worker() {
      return new Worker();
    }

    @Bean
    LimitedWorker limitedWorker() {
      return new LimitedWorker();
    }

    @Bean
    @Profile("own")
    ThreadPoolTaskExecutor ownPool() {
      var pool = new ThreadPoolTaskExecutor();
      pool.setCorePoolSize(40);
      pool.setMaxPoolSize(40);
      return pool;
    }
  }

  static class Worker {
    @Async
    public CompletableFuture<Void> call() {
      downstream.call();
      return CompletableFuture.completedFuture(null);
    }
  }

  static class LimitedWorker {
    @Async
    @ConcurrencyLimit(40)
    public CompletableFuture<Void> call() {
      downstream.call();
      return CompletableFuture.completedFuture(null);
    }
  }

  // --- computing

  static final long STEPS = 100_000_000;
  static volatile long sink;

  static void burn() {
    long x = System.nanoTime() | 1;
    for (long i = 0; i < STEPS; i++) {
      x ^= x << 13;
      x ^= x >>> 7;
      x ^= x << 17;
    }
    sink = x;
  }

  static void compute(String kind, int shots) throws Exception {
    for (int i = 0; i < 3; i++) burn();
    long t = System.nanoTime();
    burn();
    double alone = ms(t);
    for (int s = 0; s < shots; s++) {
      var futures = new ArrayList<Future<?>>();
      try (var executor =
          kind.equals("virtual")
              ? Executors.newVirtualThreadPerTaskExecutor()
              : Executors.newFixedThreadPool(Pools.CORES)) {
        t = System.nanoTime();
        for (int i = 0; i < 2 * Pools.CORES; i++) futures.add(executor.submit(Child::burn));
        Thread.sleep(20);
        long asked = System.nanoTime();
        var ran = new long[1];
        Thread.ofVirtual().start(() -> ran[0] = System.nanoTime()).join();
        for (var f : futures) f.get();
        System.out.printf("R %.1f %.2f %.1f%n", ms(t), (ran[0] - asked) / 1e6, alone);
      }
    }
  }

  static double ms(long since) {
    return (System.nanoTime() - since) / 1e6;
  }
}
