package lab.retry;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.aop.framework.Advised;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.ConcurrencyLimitBeanPostProcessor;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.resilience.annotation.RetryAnnotationBeanPostProcessor;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.resilience.retry.MethodRetryEvent;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.web.client.RestClient;

/** What the annotations really do. Counts and orders, not a measurement. */
class Semantics {
  static final AtomicInteger calls = new AtomicInteger();

  static void run() throws Exception {
    Retry.section("3 what the annotations do");
    try (var context = new AnnotationConfigApplicationContext(New.class)) {
      var bean = context.getBean(Fails.class);
      var log = context.getBean(EventLog.class);
      count("P5 @Retryable of Spring 7, all defaults", bean::defaults);
      System.out.println("P5   events: " + log.take());
      count("P5 excludes the exception that is thrown", bean::excluded);
      System.out.println("P5   events: " + log.take());
      count(
          "P5 includes IllegalStateException, thrown as the cause of a RuntimeException",
          bean::included);
      count("P6 a call of 300 ms, delay=100, timeout=500", bean::slow);
      count("P6 a call of 600 ms, delay=100, timeout=500", bean::tooSlow);
      count("P6 a method of the same bean calls it", bean::selfInvocation);
      count("P6 returns a failed CompletableFuture", () -> bean.future().get());
      interrupted(bean);
    }
    try (var context = new AnnotationConfigApplicationContext(Old.class)) {
      count(
          "P5 @Retryable of spring-retry 2.0.13, all defaults",
          context.getBean(OldFails.class)::defaults);
    }
    try (var context = new AnnotationConfigApplicationContext(NotEnabled.class)) {
      count(
          "P5 @Retryable without @EnableResilientMethods", context.getBean(Fails.class)::defaults);
    }
    template();
    order();
    starter();
    connectionFailures();
  }

  static void count(String what, Callable<?> call) {
    calls.set(0);
    long t = System.nanoTime();
    String end;
    try {
      end = "returned " + call.call();
    } catch (Throwable e) {
      end = "threw " + chain(e);
    }
    System.out.printf(
        "%s: %d calls, %d ms, %s%n", what, calls.get(), (System.nanoTime() - t) / 1_000_000, end);
  }

  static String chain(Throwable e) {
    var names = new ArrayList<String>();
    for (var x = e; x != null; x = x.getCause())
      names.add(
          x.getClass().getSimpleName()
              + (x instanceof IllegalStateException ? "(" + x.getMessage() + ")" : ""));
    return String.join(" <- ", names);
  }

  static RuntimeException failure() {
    return new IllegalStateException("call " + calls.incrementAndGet());
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  static class Fails {
    @Retryable
    public String defaults() {
      throw failure();
    }

    @Retryable(excludes = IllegalStateException.class, delay = 10)
    public String excluded() {
      throw failure();
    }

    @Retryable(includes = IllegalStateException.class, delay = 10)
    public String included() {
      throw new RuntimeException(failure());
    }

    @Retryable(delay = 100, timeout = 500)
    public String slow() {
      sleep(300);
      throw failure();
    }

    @Retryable(delay = 100, timeout = 500)
    public String tooSlow() {
      sleep(600);
      throw failure();
    }

    @Retryable(delay = 10)
    public CompletableFuture<String> future() {
      return CompletableFuture.failedFuture(failure());
    }

    @Retryable(delay = 5000)
    public String patient() {
      throw failure();
    }

    public String selfInvocation() {
      return defaults();
    }
  }

  static class OldFails {
    @org.springframework.retry.annotation.Retryable
    public String defaults() {
      throw failure();
    }
  }

  static class EventLog {
    private final List<String> events = new CopyOnWriteArrayList<>();

    @EventListener
    void on(MethodRetryEvent e) {
      events.add(
          e.getFailure().getClass().getSimpleName() + (e.isRetryAborted() ? " aborted" : ""));
    }

    List<String> take() {
      var copy = List.copyOf(events);
      events.clear();
      return copy;
    }
  }

  @Configuration
  @EnableResilientMethods
  static class New {
    @Bean
    Fails fails() {
      return new Fails();
    }

    @Bean
    EventLog eventLog() {
      return new EventLog();
    }
  }

  @Configuration
  @EnableRetry
  static class Old {
    @Bean
    OldFails oldFails() {
      return new OldFails();
    }
  }

  @Configuration
  static class NotEnabled {
    @Bean
    Fails fails() {
      return new Fails();
    }
  }

  static void interrupted(Fails bean) throws Exception {
    calls.set(0);
    var thread =
        Thread.ofVirtual()
            .start(() -> {
              long t = System.nanoTime();
              try {
                bean.patient();
              } catch (Throwable e) {
                System.out.printf(
                    "P6 interrupted while waiting 5000 ms: %d calls, after %d ms, threw %s,"
                        + " interrupt flag %b%n",
                    calls.get(),
                    (System.nanoTime() - t) / 1_000_000,
                    chain(e),
                    Thread.currentThread().isInterrupted());
              }
            });
    Thread.sleep(200);
    thread.interrupt();
    thread.join();
  }

  static void template() {
    var template =
        new RetryTemplate(RetryPolicy.builder().maxRetries(3).delay(Duration.ofMillis(10)).build());
    count(
        "P5 RetryTemplate.invoke",
        () ->
            template.invoke(
                (java.util.function.Supplier<String>)
                    () -> {
                      throw failure();
                    }));
    count(
        "P5 RetryTemplate.execute",
        () ->
            template.execute(() -> {
              throw failure();
            }));
    try {
      template.execute(() -> {
        throw failure();
      });
    } catch (RetryException e) {
      System.out.printf(
          "P5   RetryException: retryCount %d, exceptions %d, message: %s%n",
          e.getRetryCount(), e.getExceptions().size(), e.getMessage().replaceAll("'.*'", "'...'"));
    }
  }

  // --- both annotations: is the permit held while waiting for the retry?

  interface Work {
    String run(String who, boolean fail);
  }

  /** Fails the first time for the caller that wants it. Prints nothing, keeps a log. */
  static class Body {
    final List<String> log = new CopyOnWriteArrayList<>();
    final AtomicInteger failures = new AtomicInteger();

    String run(String who, boolean fail) {
      log.add(who);
      sleep(50);
      if (fail && failures.getAndIncrement() == 0) throw new IllegalStateException(who);
      return who;
    }
  }

  static class Both implements Work {
    final Body body;

    Both(Body body) {
      this.body = body;
    }

    @Override
    @Retryable(maxRetries = 1, delay = 300)
    @ConcurrencyLimit(1)
    public String run(String who, boolean fail) {
      return body.run(who, fail);
    }
  }

  static class BothReject implements Work {
    final Body body;

    BothReject(Body body) {
      this.body = body;
    }

    @Override
    @Retryable(maxRetries = 1, delay = 300)
    @ConcurrencyLimit(limit = 1, policy = ConcurrencyLimit.ThrottlePolicy.REJECT)
    public String run(String who, boolean fail) {
      return body.run(who, fail);
    }
  }

  static class Inner implements Work {
    final Body body;

    Inner(Body body) {
      this.body = body;
    }

    @Override
    @ConcurrencyLimit(1)
    public String run(String who, boolean fail) {
      return body.run(who, fail);
    }
  }

  static class InnerReject implements Work {
    final Body body;

    InnerReject(Body body) {
      this.body = body;
    }

    @Override
    @ConcurrencyLimit(limit = 1, policy = ConcurrencyLimit.ThrottlePolicy.REJECT)
    public String run(String who, boolean fail) {
      return body.run(who, fail);
    }
  }

  static class Outer implements Work {
    final Work inner;

    Outer(Work inner) {
      this.inner = inner;
    }

    @Override
    @Retryable(maxRetries = 1, delay = 300)
    public String run(String who, boolean fail) {
      return inner.run(who, fail);
    }
  }

  @Configuration
  @EnableResilientMethods
  static class DefaultOrder {
    @Bean
    Body body() {
      return new Body();
    }

    @Bean
    Work both(Body body) {
      return new Both(body);
    }

    @Bean
    Work bothReject(Body body) {
      return new BothReject(body);
    }

    @Bean
    Work inner(Body body) {
      return new Inner(body);
    }

    @Bean
    Work innerReject(Body body) {
      return new InnerReject(body);
    }

    @Bean
    Work twoBeans(Work inner) {
      return new Outer(inner);
    }

    @Bean
    Work twoBeansReject(Work innerReject) {
      return new Outer(innerReject);
    }
  }

  /** No @EnableResilientMethods: the later post-processor puts its advice outside. */
  @Configuration
  static class OwnOrder {
    @Bean
    static ConcurrencyLimitBeanPostProcessor limitFirst() {
      var p = new ConcurrencyLimitBeanPostProcessor();
      p.setOrder(Ordered.LOWEST_PRECEDENCE - 2);
      return p;
    }

    @Bean
    static RetryAnnotationBeanPostProcessor retrySecond() {
      var p = new RetryAnnotationBeanPostProcessor();
      p.setOrder(Ordered.LOWEST_PRECEDENCE - 1);
      return p;
    }

    @Bean
    Body body() {
      return new Body();
    }

    @Bean
    Work both(Body body) {
      return new Both(body);
    }
  }

  static void order() throws Exception {
    System.out.println(
        "P7 one permit. A fails once and waits 300 ms for its retry, B arrives in that time (B"
            + " wants the permit while A sleeps)");
    try (var c = new AnnotationConfigApplicationContext(DefaultOrder.class)) {
      aAndB("both annotations on one method", c.getBean("both", Work.class), c.getBean(Body.class));
      aAndB(
          "two beans, retry outside       ",
          c.getBean("twoBeans", Work.class),
          c.getBean(Body.class));
    }
    try (var c = new AnnotationConfigApplicationContext(OwnOrder.class)) {
      aAndB(
          "one method, own order          ", c.getBean("both", Work.class), c.getBean(Body.class));
    }
    System.out.println("P7 one permit, policy REJECT. A works, B arrives in that time");
    try (var c = new AnnotationConfigApplicationContext(DefaultOrder.class)) {
      reject("both annotations on one method", c.getBean("bothReject", Work.class));
      reject("two beans, retry outside       ", c.getBean("twoBeansReject", Work.class));
    }
  }

  static void aAndB(String what, Work work, Body body) throws Exception {
    body.log.clear();
    body.failures.set(0);
    var a = Thread.ofVirtual().start(() -> work.run("A", true));
    Thread.sleep(120);
    long t = System.nanoTime();
    work.run("B", false);
    long took = (System.nanoTime() - t) / 1_000_000;
    a.join();
    System.out.printf(
        "P7 %s: the work ran in the order %s, B took %d ms%s%n",
        what,
        body.log,
        took,
        work instanceof Advised advised && advised.getAdvisors().length > 1
            ? ", outermost first: " + advisors(advised)
            : "");
  }

  static String advisors(Advised advised) {
    return Arrays.stream(advised.getAdvisors())
        .map(x -> x.getAdvice().getClass().getSimpleName())
        .collect(Collectors.joining(", "));
  }

  static void reject(String what, Work work) throws Exception {
    var a = Thread.ofVirtual().start(() -> work.run("A", false));
    Thread.sleep(20);
    long t = System.nanoTime();
    String end;
    try {
      end = "returned " + work.run("B", false);
    } catch (RuntimeException e) {
      end = "threw " + e.getClass().getSimpleName();
    }
    System.out.printf("P7 %s: B %s after %d ms%n", what, end, (System.nanoTime() - t) / 1_000_000);
    a.join();
  }

  // --- the Resilience4j starter, built against Boot 4.0.0, on this Boot version

  static class Remote {
    @CircuitBreaker(name = "supplier")
    public String call() {
      throw failure();
    }
  }

  @Configuration
  @EnableAutoConfiguration
  static class Starter {
    @Bean
    Remote remote() {
      return new Remote();
    }
  }

  static void starter() {
    try (var c =
        new SpringApplicationBuilder(Starter.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.main.banner-mode=off",
                "logging.level.root=error",
                "resilience4j.circuitbreaker.instances.supplier.sliding-window-size=10",
                "resilience4j.circuitbreaker.instances.supplier.minimum-number-of-calls=10")
            .run()) {
      calls.set(0);
      int notPermitted = 0;
      for (int i = 0; i < 100; i++)
        try {
          c.getBean(Remote.class).call();
        } catch (CallNotPermittedException e) {
          notPermitted++;
        } catch (IllegalStateException e) {
          /* counted */
        }
      var meters =
          c.getBean(MeterRegistry.class).getMeters().stream()
              .map(m -> m.getId().getName())
              .filter(n -> n.startsWith("resilience4j"))
              .distinct()
              .sorted()
              .toList();
      System.out.printf(
          "P8 resilience4j-spring-boot4 on Boot %s: 100 failing calls, %d reached the method, %d"
              + " stopped by the breaker, state %s%n",
          SpringBootVersion.getVersion(),
          calls.get(),
          notPermitted,
          c.getBean(CircuitBreakerRegistry.class).circuitBreaker("supplier").getState());
      System.out.println("P8   metrics: " + meters);
    }
  }

  // --- for the exercise: what a RestClient throws, so that includes can tell the cases apart

  static void connectionFailures() throws Exception {
    int free;
    try (var s = new ServerSocket(0)) {
      free = s.getLocalPort();
    }
    System.out.println(
        "exercise: RestClient on the JDK client, connection refused: "
            + rest("http://127.0.0.1:" + free));
    try (var silent = new ServerSocket()) {
      silent.bind(new InetSocketAddress("127.0.0.1", 0));
      System.out.println(
          "exercise: RestClient on the JDK client, read timeout:       "
              + rest("http://127.0.0.1:" + silent.getLocalPort()));
    }
    // a listener whose backlog is full does not answer a new connection
    var fillers = new ArrayList<Socket>();
    try (var full = new ServerSocket()) {
      full.bind(new InetSocketAddress("127.0.0.1", 0), 1);
      for (int i = 0; i < 16; i++) {
        var s = new Socket();
        fillers.add(s);
        try {
          s.connect(full.getLocalSocketAddress(), 100);
        } catch (SocketTimeoutException e) {
          break;
        }
      }
      System.out.println(
          "exercise: RestClient on the JDK client, connect timeout:    "
              + rest("http://127.0.0.1:" + full.getLocalPort()));
    } finally {
      for (var s : fillers) s.close();
    }
  }

  static String rest(String url) {
    long t = System.nanoTime();
    try (var http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofMillis(200))
            .build()) {
      var factory = new JdkClientHttpRequestFactory(http);
      factory.setReadTimeout(Duration.ofMillis(400));
      return RestClient.builder()
          .requestFactory(factory)
          .build()
          .get()
          .uri(url)
          .retrieve()
          .body(String.class);
    } catch (RuntimeException e) {
      return chain(e) + ", after " + (System.nanoTime() - t) / 1_000_000 + " ms";
    }
  }
}
