package lab.container;

import static org.springframework.context.annotation.Bean.Bootstrap.BACKGROUND;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Lazy;

/**
 * Section 3 (optional): a slow bean on a background thread. Sleeps stand for the work, only the
 * order of magnitude counts.
 */
class Background {
  static final int SLOW = 800, OTHER = 600, REPEATS = 40;
  static volatile int slowMs = SLOW, otherMs = OTHER;
  static volatile String slowThread;
  static volatile long t0, dependentAt;

  record Slow() {
    Slow {
      slowThread =
          (Thread.currentThread().isVirtual() ? "virtual " : "") + Thread.currentThread().getName();
      sleep(slowMs);
    }
  }

  record Other() {
    Other {
      sleep(otherMs);
    }
  }

  record Dependent(Object slow) {
    Dependent {
      dependentAt = ms();
    }
  }

  record Late() {}

  static void run() {
    Kit.section(
        "3 (optional) slow bean " + SLOW + " ms, another bean on the main thread " + OTHER + " ms");
    try (var warmUp = Kit.start(List.of(Boot.class))) {}
    measure("P9", "neither of them", List.of(Boot.class));
    measure(
        "P9", "both on the main thread", List.of(Boot.class, SlowOnMain.class, OtherConfig.class));
    measure(
        "P9",
        "BACKGROUND, executor of Boot",
        List.of(Boot.class, SlowInBackground.class, OtherConfig.class));
    measure(
        "--",
        "same, spring.threads.virtual.enabled=true",
        List.of(Boot.class, SlowInBackground.class, OtherConfig.class),
        "--spring.threads.virtual.enabled=true");
    measure(
        "P9",
        "BACKGROUND, own ExecutorService bean",
        List.of(Boot.class, OwnPool.class, SlowInBackground.class, OtherConfig.class));
    measure(
        "--",
        "same, spring.task.execution.mode=force",
        List.of(Boot.class, OwnPool.class, SlowInBackground.class, OtherConfig.class),
        "--spring.task.execution.mode=force");
    measure(
        "--",
        "same, plus a bean named bootstrapExecutor",
        List.of(
            Boot.class,
            OwnPool.class,
            BootstrapPool.class,
            SlowInBackground.class,
            OtherConfig.class));
    measure(
        "--",
        "BACKGROUND, no auto-configuration at all",
        List.of(SlowInBackground.class, OtherConfig.class));

    System.out.println("\nwho waits for the slow bean");
    measure(
        "P9",
        "slow, other, dependent",
        List.of(Boot.class, SlowInBackground.class, OtherConfig.class, Direct.class));
    measure(
        "P9",
        "dependent, slow, other",
        List.of(Boot.class, Direct.class, SlowInBackground.class, OtherConfig.class));
    // the main thread waits only if the background thread has already begun with the bean, so one
    // run proves nothing
    slowMs = 20;
    otherMs = 10;
    repeat("P9", "slow, dependent", List.of(Boot.class, SlowInBackground.class, Direct.class));
    repeat(
        "P9",
        "slow, a 10 ms bean, dependent",
        List.of(Boot.class, SlowInBackground.class, OtherConfig.class, Direct.class));
    repeat("P9", "dependent, slow", List.of(Boot.class, Direct.class, SlowInBackground.class));
    slowMs = SLOW;
    otherMs = OTHER;
    measure(
        "--",
        "dependent with ObjectProvider, slow, other",
        List.of(Boot.class, Provider.class, SlowInBackground.class, OtherConfig.class));
    lazyBean();

    System.out.println("\nthe slow bean needs a bean itself");
    slowMs = 20;
    repeat(
        "--",
        "needed bean declared later",
        List.of(Boot.class, SlowNeedsLate.class, LateConfig.class));
    repeat(
        "--",
        "needed bean declared earlier",
        List.of(Boot.class, LateConfig.class, SlowNeedsLate.class));
    repeat(
        "--",
        "declared later, with @DependsOn",
        List.of(Boot.class, SlowDependsOnLate.class, LateConfig.class));
    slowMs = SLOW;
    measure(
        "--",
        "needed bean declared earlier",
        List.of(Boot.class, LateConfig.class, SlowNeedsLate.class));
    measure(
        "--",
        "declared later, with @DependsOn",
        List.of(Boot.class, SlowDependsOnLate.class, LateConfig.class));
  }

  static void measure(String id, String what, List<Class<?>> sources, String... args) {
    slowThread = "-";
    dependentAt = -1;
    t0 = System.nanoTime();
    Kit.with(
        id,
        what,
        sources,
        c -> {
          Kit.line(
              id,
              what,
              "started after "
                  + ms()
                  + " ms, slow bean on thread "
                  + slowThread
                  + (dependentAt < 0 ? "" : ", dependent created after " + dependentAt + " ms"));
          Kit.LOG.list.stream()
              .filter(e -> e.getFormattedMessage().contains("background init"))
              .forEach(e ->
                  System.out.println("       | " + e.getLevel() + " " + e.getFormattedMessage()));
        },
        args);
  }

  static void repeat(String id, String what, List<Class<?>> sources) {
    int ok = 0;
    var failures = new java.util.TreeSet<String>();
    for (int i = 0; i < REPEATS; i++) {
      try (var c = Kit.start(sources)) {
        ok++;
      } catch (Exception e) {
        Throwable root = e;
        while (root.getCause() != null) root = root.getCause();
        failures.add(Kit.shorten(root));
      }
    }
    Kit.line(id, what + ", " + REPEATS + " starts", ok + " succeed, " + (REPEATS - ok) + " fail");
    failures.forEach(f -> System.out.println("       | " + f));
  }

  static void lazyBean() {
    t0 = System.nanoTime();
    Kit.with(
        "--",
        "BACKGROUND + @Lazy",
        List.of(Boot.class, SlowLazy.class, OtherConfig.class),
        c -> {
          long started = ms();
          c.getBean(Slow.class);
          Kit.line(
              "--",
              "BACKGROUND + @Lazy on the slow bean, other",
              "started after " + started + " ms, first access returned after " + ms() + " ms");
        });
  }

  static long ms() {
    return (System.nanoTime() - t0) / 1_000_000;
  }

  static void sleep(int ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // --- configurations, their order in the list is the order of the beans

  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
  static class Boot {}

  @Configuration(proxyBeanMethods = false)
  static class SlowOnMain {
    @Bean
    Slow slow() {
      return new Slow();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class SlowInBackground {
    @Bean(bootstrap = BACKGROUND)
    Slow slow() {
      return new Slow();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class SlowLazy {
    @Bean(bootstrap = BACKGROUND)
    @Lazy
    Slow slow() {
      return new Slow();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OtherConfig {
    @Bean
    Other other() {
      return new Other();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OwnPool {
    @Bean
    ExecutorService supplierPool() {
      return Executors.newVirtualThreadPerTaskExecutor();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class BootstrapPool {
    @Bean
    Executor bootstrapExecutor() {
      return Executors.newFixedThreadPool(2, Thread.ofPlatform().name("bootstrap-", 1).factory());
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Direct {
    @Bean
    Dependent dependent(Slow slow) {
      return new Dependent(slow);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Provider {
    @Bean
    Dependent dependent(ObjectProvider<Slow> slow) {
      return new Dependent(slow);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class LateConfig {
    @Bean
    Late late() {
      return new Late();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class SlowNeedsLate {
    @Bean(bootstrap = BACKGROUND)
    Slow slow(Late late) {
      return new Slow();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class SlowDependsOnLate {
    @Bean(bootstrap = BACKGROUND)
    @DependsOn("late")
    Slow slow(Late late) {
      return new Slow();
    }
  }
}
