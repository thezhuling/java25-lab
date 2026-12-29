package lab.scoped;

import static lab.scoped.ScopedValues.ID;
import static lab.scoped.ScopedValues.section;
import static lab.scoped.ScopedValues.show;
import static lab.scoped.ScopedValues.withId;

import io.micrometer.context.ContextRegistry;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.TaskDecorator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** ThreadLocals that belong to a framework, and how Spring carries them to another thread. */
@SpringBootApplication
@EnableAsync
class BootPart {
  @Component
  static class Worker {
    @Async
    public CompletableFuture<String> read() {
      return CompletableFuture.completedFuture(ids());
    }

    static String ids() {
      return "MDC "
          + MDC.get("id")
          + ", ScopedValue "
          + ID.orElse("unbound")
          + ", in "
          + Thread.currentThread().getName()
          + (Thread.currentThread().isVirtual() ? " (virtual)" : "");
    }
  }

  /** One bean for both: copy the MDC, bind the scoped value again. */
  @Bean
  @Profile("decorator")
  TaskDecorator idDecorator() {
    return task -> {
      var map = MDC.getCopyOfContextMap();
      var id = ID.isBound() ? ID.get() : null;
      return () -> {
        var before = MDC.getCopyOfContextMap();
        if (map == null) MDC.clear();
        else MDC.setContextMap(map);
        try {
          if (id == null) task.run();
          else ScopedValue.where(ID, id).run(task);
        } finally {
          if (before == null) MDC.clear();
          else MDC.setContextMap(before);
        }
      };
    };
  }

  @Bean(destroyMethod = "shutdown")
  @Profile("own-pool")
  ExecutorService ownPool() {
    return Executors.newFixedThreadPool(1, r -> new Thread(r, "own-pool"));
  }

  static void run() throws Exception {
    try (var ctx = start("none")) {
      transactions(ctx);
    }

    section("8 Spring Boot carries the MDC to @Async");
    async("nothing configured", "none");
    async("propagate-context=true", "none", "spring.task.execution.propagate-context=true");
    ContextRegistry.getInstance()
        .registerThreadLocalAccessor(
            new Slf4jThreadLocalAccessor()); // global, so it comes after the run without it
    async(
        "propagate-context=true and Slf4jThreadLocalAccessor registered",
        "none",
        "spring.task.execution.propagate-context=true");
    async("a TaskDecorator bean", "decorator");
    async(
        "a TaskDecorator bean, virtual threads",
        "decorator",
        "spring.threads.virtual.enabled=true");
    async("a TaskDecorator bean, and an ExecutorService bean exists", "decorator,own-pool");
    try (var ctx = start("decorator,own-pool")) {
      show(
          "P9 a TaskDecorator bean, task submitted to that ExecutorService",
          () -> withId("A", () -> ctx.getBean(ExecutorService.class).submit(Worker::ids).get()));
    }
  }

  static void transactions(ConfigurableApplicationContext ctx) {
    section("7 transactions live in ThreadLocals of the framework");
    var jdbc = ctx.getBean(JdbcTemplate.class);
    jdbc.execute("create table t (who varchar(20))");
    show(
        "P9 transaction active: in it, in another thread, afterwards",
        () -> {
          var seen = new StringBuilder();
          try (var other = Executors.newVirtualThreadPerTaskExecutor()) {
            ctx.getBean(TransactionTemplate.class)
                .executeWithoutResult(status -> {
                  seen.append(TransactionSynchronizationManager.isActualTransactionActive());
                  jdbc.update("insert into t values ('same thread')");
                  seen.append(", ")
                      .append(
                          ScopedValues.unchecked(() ->
                              other
                                  .submit(() -> {
                                    jdbc.update("insert into t values ('other thread')");
                                    return TransactionSynchronizationManager
                                        .isActualTransactionActive();
                                  })
                                  .get()));
                  status.setRollbackOnly();
                });
          }
          return seen.append(", ")
              .append(TransactionSynchronizationManager.isActualTransactionActive());
        });
    show(
        "P9 connections still bound to this thread afterwards",
        () -> TransactionSynchronizationManager.getResourceMap().size());
    show(
        "P9 rows left after the rollback",
        () -> jdbc.queryForList("select who from t", String.class));
  }

  static void async(String what, String profiles, String... properties) throws Exception {
    try (var ctx = start(profiles, properties)) {
      show("P9 " + what, () -> withId("A", () -> ctx.getBean(Worker.class).read().get()));
    }
  }

  static ConfigurableApplicationContext start(String profiles, String... properties) {
    return new SpringApplicationBuilder(BootPart.class)
        .profiles(profiles.split(","))
        .properties(properties)
        .properties("spring.main.banner-mode=off", "logging.level.root=warn")
        .run();
  }
}
