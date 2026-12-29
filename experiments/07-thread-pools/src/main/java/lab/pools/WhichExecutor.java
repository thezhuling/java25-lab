package lab.pools;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 60 @Async calls that all block: how many get a thread, and whose threads are they? Every pool of
 * our own has 4 threads.
 */
class WhichExecutor {
  static final int CALLS = 60;

  @Configuration
  @EnableAutoConfiguration
  @EnableAsync
  static class App {
    @Bean
    Worker worker() {
      return new Worker();
    }
  }

  @Configuration
  @EnableScheduling
  static class Scheduling {}

  static class Worker {
    final Set<Thread> running = ConcurrentHashMap.newKeySet();
    final CountDownLatch gate = new CountDownLatch(1);

    @Async
    public void unnamed() {
      block();
    }

    @Async("ownPool")
    public void named() {
      block();
    }

    // the bean is a proxy without fields of its own, so ask it through methods
    public Set<Thread> running() {
      return Set.copyOf(running);
    }

    public void open() {
      gate.countDown();
    }

    private void block() {
      running.add(Thread.currentThread());
      try {
        gate.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  static void run() throws Exception {
    show("no executor bean", _ -> {});
    show(
        "no executor bean, simple.concurrency-limit=10",
        _ -> {},
        "spring.task.execution.simple.concurrency-limit=10");
    show(
        "Executor               ownPool",
        c -> c.registerBean("ownPool", Executor.class, WhichExecutor::pool));
    show("ExecutorService        ownPool", ownPool());
    show("ThreadPoolTaskExecutor ownPool", c -> taskExecutor(c, "ownPool"));
    show(
        "ExecutorService        taskExecutor",
        c -> c.registerBean("taskExecutor", ExecutorService.class, WhichExecutor::pool));
    show(
        "ExecutorService        applicationTaskExecutor",
        c -> c.registerBean("applicationTaskExecutor", ExecutorService.class, WhichExecutor::pool));
    show(
        "ThreadPoolTaskExecutor poolA and poolB",
        c -> {
          taskExecutor(c, "poolA");
          taskExecutor(c, "poolB");
        });
    show(
        "ThreadPoolTaskExecutor poolA and taskExecutor",
        c -> {
          taskExecutor(c, "poolA");
          taskExecutor(c, "taskExecutor");
        });
    System.out.println("what can be done about an ExecutorService named ownPool:");
    show(
        "  + simple.concurrency-limit=10",
        ownPool(),
        "spring.task.execution.simple.concurrency-limit=10");
    show("  + @EnableScheduling", ownPool(), "lab.scheduling=true");
    show("  + mode=force", ownPool(), "spring.task.execution.mode=force");
    show(
        "  + mode=force, simple.concurrency-limit=10",
        ownPool(),
        "spring.task.execution.mode=force",
        "spring.task.execution.simple.concurrency-limit=10");
    show(
        "  + defaultCandidate=false",
        c ->
            c.registerBean(
                "ownPool",
                ExecutorService.class,
                WhichExecutor::pool,
                d -> ((AbstractBeanDefinition) d).setDefaultCandidate(false)));
    show("  + @Async(\"ownPool\")", ownPool(), "lab.named=true");
  }

  static Consumer<GenericApplicationContext> ownPool() {
    return c -> c.registerBean("ownPool", ExecutorService.class, WhichExecutor::pool);
  }

  static ExecutorService pool() {
    return Executors.newFixedThreadPool(4, r -> new Thread(r, "own-pool"));
  }

  static void taskExecutor(GenericApplicationContext c, String name) {
    c.registerBean(
        name,
        ThreadPoolTaskExecutor.class,
        () -> {
          var pool = new ThreadPoolTaskExecutor();
          pool.setCorePoolSize(4);
          pool.setMaxPoolSize(4);
          return pool;
        });
  }

  static void show(String what, Consumer<GenericApplicationContext> beans, String... properties)
      throws Exception {
    System.out.printf(
        "P5 %-50s switch off: %-48s switch on: %s%n",
        what, use(beans, "false", properties), use(beans, "true", properties));
  }

  static String use(Consumer<GenericApplicationContext> beans, String virtual, String... properties)
      throws Exception {
    boolean scheduling = List.of(properties).contains("lab.scheduling=true"),
        named = List.of(properties).contains("lab.named=true");
    var sources =
        scheduling ? new Class<?>[] {App.class, Scheduling.class} : new Class<?>[] {App.class};
    try (var ctx =
        new SpringApplicationBuilder(sources)
            .properties(properties)
            .properties(
                "spring.threads.virtual.enabled=" + virtual,
                "spring.main.banner-mode=off",
                "logging.level.root=warn")
            .initializers((GenericApplicationContext c) -> beans.accept(c))
            .run()) {
      var worker = ctx.getBean(Worker.class);
      // a throttled executor blocks the thread that submits, so that must not be this one
      var submitter =
          Thread.ofVirtual()
              .start(() -> {
                for (int i = 0; i < CALLS; i++)
                  if (named) worker.named();
                  else worker.unnamed();
              });
      Thread.sleep(200);
      var threads = worker.running();
      worker.open();
      submitter.join();
      var one = threads.iterator().next();
      return "%2d of %d on %s %s"
          .formatted(
              threads.size(),
              CALLS,
              one.isVirtual() ? "virtual " : "platform",
              one.getName().replaceAll("-?\\d+$", ""));
    }
  }
}
