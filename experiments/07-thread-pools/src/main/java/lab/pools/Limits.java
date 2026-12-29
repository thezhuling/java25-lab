package lab.pools;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.ConcurrencyLimit.ThrottlePolicy;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * @ConcurrencyLimit, simple.concurrency-limit, a semaphore and mapConcurrent: what they count, who
 * waits, what happens above the limit.
 */
class Limits {
  static final int CALLS = 20;

  /** The highest number of calls that were in here at the same time. */
  static class Meter {
    private final AtomicInteger now = new AtomicInteger(), max = new AtomicInteger();

    void stay(int ms) {
      max.accumulateAndGet(now.incrementAndGet(), Math::max);
      try {
        Thread.sleep(ms);
      } catch (InterruptedException e) {
        throw new IllegalStateException("interrupted");
      } finally {
        now.decrementAndGet();
      }
    }
  }

  static volatile Meter meter;

  @Configuration
  @EnableAutoConfiguration
  @EnableAsync
  static class App {
    @Bean
    Service service() {
      return new Service();
    }

    @Bean
    WholeClass wholeClass() {
      return new WholeClass();
    }

    @Bean
    @Scope("prototype")
    WholeClass another() {
      return new WholeClass();
    }

    @Bean
    Plain plain() {
      return new Plain();
    }
  }

  @Configuration
  @EnableResilientMethods
  static class Resilient {}

  static class Service {
    @ConcurrencyLimit(3)
    public void a() {
      meter.stay(50);
    }

    @ConcurrencyLimit(3)
    public void b() {
      meter.stay(50);
    }

    @ConcurrencyLimit(limitString = "${lab.limit}")
    public void fromProperty() {
      meter.stay(50);
    }

    public void callsA() {
      a();
    }

    @ConcurrencyLimit(3)
    public CompletableFuture<Void> returnsAtOnce() {
      return CompletableFuture.runAsync(() -> meter.stay(50), Thread::startVirtualThread);
    }

    @ConcurrencyLimit(1)
    public void one(int ms) {
      meter.stay(ms);
    }

    @ConcurrencyLimit(value = 1, policy = ThrottlePolicy.REJECT)
    public void oneOrReject(int ms) {
      meter.stay(ms);
    }

    @ConcurrencyLimit(value = 1, accessTimeout = "100ms")
    public void oneOrTimeout(int ms) {
      meter.stay(ms);
    }

    @Async
    @ConcurrencyLimit(value = 1, policy = ThrottlePolicy.REJECT)
    public CompletableFuture<Void> asyncOneOrReject(int ms) {
      meter.stay(ms);
      return CompletableFuture.completedFuture(null);
    }
  }

  @ConcurrencyLimit(3)
  static class WholeClass {
    public void a() {
      meter.stay(50);
    }

    public void b() {
      meter.stay(50);
    }
  }

  static class Plain {
    @Async
    public CompletableFuture<Void> stay(int ms) {
      meter.stay(ms);
      return CompletableFuture.completedFuture(null);
    }
  }

  static void run() throws Exception {
    System.out.println(CALLS + " calls at the same time, highest concurrency:");
    try (var ctx = start(App.class)) {
      print(
          "P6 @ConcurrencyLimit(3) without @EnableResilientMethods",
          max(ctx.getBean(Service.class)::a));
    }
    try (var ctx = start(App.class, Resilient.class)) {
      annotation(ctx);
      aboveTheLimit(ctx.getBean(Service.class));
    }
    rejectedByTheExecutor();
    boundedQueue();
    streams();
  }

  // --- P6

  static void annotation(ConfigurableApplicationContext ctx) throws Exception {
    var service = ctx.getBean(Service.class);
    var whole = ctx.getBean("wholeClass", WholeClass.class);
    print("P6 @ConcurrencyLimit(3), virtual threads", max(service::a));
    print(
        "P6 @ConcurrencyLimit(3), 20 platform threads",
        max(Executors.newFixedThreadPool(CALLS), service::a));
    print("P6 @ConcurrencyLimit(3), called by another method of the class", max(service::callsA));
    print("P6 two methods with @ConcurrencyLimit(3) each", max(service::a, service::b));
    print("P6 two methods, @ConcurrencyLimit(3) on the class", max(whole::a, whole::b));
    print(
        "P6 the method returns an unfinished CompletableFuture",
        max(() -> service.returnsAtOnce().join()));
    print(
        "   @ConcurrencyLimit(3) on the class, two beans of the class",
        max(whole::a, ((WholeClass) ctx.getBean("another"))::a));
    print("   limitString = \"${lab.limit}\", lab.limit=7", max(service::fromProperty));
  }

  static int max(Runnable... calls) throws Exception {
    return max(Executors.newVirtualThreadPerTaskExecutor(), calls);
  }

  static int max(ExecutorService executor, Runnable... calls) throws Exception {
    meter = new Meter();
    try (executor) {
      for (int i = 0; i < CALLS; i++) executor.submit(calls[i % calls.length]);
    }
    return meter.max.get();
  }

  // --- P7

  static void aboveTheLimit(Service service) throws Exception {
    System.out.println("limit 1, the first call takes 400 ms, the second one comes 50 ms later:");
    second("P7 @ConcurrencyLimit", service::one);
    second("P7 @ConcurrencyLimit, policy REJECT", service::oneOrReject);
    second("P7 @ConcurrencyLimit, accessTimeout 100ms", service::oneOrTimeout);
    meter = new Meter();
    asyncSecond("P7 @Async + @ConcurrencyLimit, policy REJECT", service::asyncOneOrReject);
  }

  static void second(String what, Consumer<Integer> call) throws Exception {
    meter = new Meter();
    var first = Thread.ofVirtual().start(() -> call.accept(400));
    Thread.sleep(50);
    long t = System.nanoTime();
    String outcome;
    try {
      call.accept(0);
      outcome = "ran";
    } catch (RejectedExecutionException e) {
      outcome = e.getClass().getSimpleName() + ": " + e.getMessage();
    }
    System.out.printf("%-46s after about %3d ms: %s%n", what, rounded(t), outcome);
    first.join();
  }

  interface AsyncCall {
    CompletableFuture<Void> with(int ms);
  }

  static void asyncSecond(String what, AsyncCall call) throws Exception {
    var first = call.with(400);
    Thread.sleep(50);
    long t = System.nanoTime();
    String outcome;
    try {
      var future = call.with(0);
      outcome = "the call returned after about " + rounded(t) + " ms, ";
      try {
        future.get();
        outcome += "the future is fine";
      } catch (ExecutionException e) {
        outcome += "the future holds " + e.getCause().getClass().getSimpleName();
      }
    } catch (RejectedExecutionException e) {
      outcome = "the call itself threw " + e.getClass().getSimpleName();
    }
    System.out.printf("%-46s %s, all over after about %d ms%n", what, outcome, rounded(t));
    first.join();
  }

  static void rejectedByTheExecutor() throws Exception {
    for (var reject : List.of("false", "true")) {
      try (var ctx =
          start(
              new Class<?>[] {App.class},
              "spring.task.execution.simple.concurrency-limit=1",
              "spring.task.execution.simple.reject-tasks-when-limit-reached=" + reject)) {
        meter = new Meter();
        asyncSecond(
            "P7 simple.concurrency-limit" + (reject.equals("true") ? ", reject-tasks-when..." : ""),
            ctx.getBean(Plain.class)::stay);
      }
    }
  }

  /** No replacement for this one: a queue of a fixed length. */
  static void boundedQueue() {
    int ok = 0, rejected = 0;
    try (var pool =
        new ThreadPoolExecutor(
            2,
            2,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(3),
            new ThreadPoolExecutor.AbortPolicy())) {
      for (int i = 0; i < 10; i++)
        try {
          pool.execute(() -> new Meter().stay(100));
          ok++;
        } catch (RejectedExecutionException e) {
          rejected++;
        }
    }
    System.out.printf(
        "   ThreadPoolExecutor, 2 threads, queue of 3, 10 tasks at once: %d accepted, %d"
            + " rejected%n",
        ok, rejected);
  }

  // --- P8

  static void streams() throws Exception {
    System.out.println("mapConcurrent(4):");
    System.out.println(
        "P8 the first ones are the slowest, results: "
            + IntStream.range(0, 8)
                .boxed()
                .gather(
                    Gatherers.mapConcurrent(
                        4,
                        i -> {
                          new Meter().stay(100 - 10 * i);
                          return i;
                        }))
                .toList());

    Runnable stream =
        () ->
            IntStream.range(0, CALLS)
                .boxed()
                .gather(
                    Gatherers.mapConcurrent(
                        4,
                        i -> {
                          meter.stay(50);
                          return i;
                        }))
                .toList();
    meter = new Meter();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      executor.submit(stream);
    }
    int one = meter.max.get();
    meter = new Meter();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      executor.submit(stream);
      executor.submit(stream);
    }
    print("P8 highest concurrency, one stream " + one + ", two streams", meter.max.get());

    var gatherer = new ArrayList<Long>();
    var semaphore = new ArrayList<Long>();
    for (int r = 0; r < 3; r++) {
      gatherer.add(slowHead(true));
      semaphore.add(slowHead(false));
    }
    System.out.println(
        "P8 first of 20 takes 500 ms, the others 50 ms: mapConcurrent(4) "
            + gatherer
            + " ms, 4 permits "
            + semaphore
            + " ms");
    failing();
  }

  static long slowHead(boolean gatherer) throws Exception {
    meter = new Meter();
    long t = System.nanoTime();
    var in = IntStream.range(0, CALLS).boxed();
    if (gatherer)
      in.gather(
              Gatherers.mapConcurrent(
                  4,
                  i -> {
                    meter.stay(i == 0 ? 500 : 50);
                    return i;
                  }))
          .toList();
    else {
      var permits = new Semaphore(4, true);
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        in.forEach(i ->
            executor.submit(() -> {
              permits.acquireUninterruptibly();
              try {
                meter.stay(i == 0 ? 500 : 50);
              } finally {
                permits.release();
              }
            }));
      }
    }
    return (System.nanoTime() - t) / 1_000_000;
  }

  /** Element 1 fails at once, element 0 needs 300 ms, all others 2 s. */
  static void failing() {
    var started = ConcurrentHashMap.<Integer>newKeySet();
    var interrupted = ConcurrentHashMap.<Integer>newKeySet();
    var received = new ArrayList<Integer>();
    long t = System.nanoTime();
    try {
      IntStream.range(0, CALLS)
          .boxed()
          .gather(
              Gatherers.mapConcurrent(
                  4,
                  i -> {
                    started.add(i);
                    if (i == 1) throw new IllegalArgumentException("element 1");
                    try {
                      Thread.sleep(i == 0 ? 300 : 2000);
                    } catch (InterruptedException e) {
                      interrupted.add(i);
                    }
                    return i;
                  }))
          .forEach(received::add);
    } catch (IllegalArgumentException e) {
      System.out.printf(
          "P8 element 1 fails at once, element 0 takes 300 ms: %s thrown after about %d ms,"
              + " received %s, started %s, interrupted %s%n",
          e, rounded(t), received, new TreeSet<>(started), new TreeSet<>(interrupted));
    }
  }

  // ---

  static long rounded(long since) {
    return Math.round((System.nanoTime() - since) / 5e7) * 50;
  }

  static void print(String what, int max) {
    System.out.printf("%-62s %d%n", what, max);
  }

  static ConfigurableApplicationContext start(Class<?>... sources) {
    return start(sources, "lab.limit=7");
  }

  static ConfigurableApplicationContext start(Class<?>[] sources, String... properties) {
    return new SpringApplicationBuilder(sources)
        .properties(properties)
        .properties(
            "lab.limit=7",
            "spring.threads.virtual.enabled=true",
            "spring.main.banner-mode=off",
            "logging.level.root=warn")
        .run();
  }
}
