package lab.faults;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.util.ConcurrencyThrottleSupport;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * The service under test, in a JVM of its own: one search asks three suppliers, with the settings
 * the exercise starts from.
 */
@SpringBootApplication
@ImportHttpServices(group = "alpha", types = Service.Alpha.class)
@ImportHttpServices(group = "beta", types = Service.Beta.class)
@ImportHttpServices(group = "gamma", types = Service.Gamma.class)
public class Service {
  interface Alpha {
    @GetExchange("/alpha")
    String ask();
  }

  interface Beta {
    @GetExchange("/beta")
    String ask();
  }

  interface Gamma {
    @PostExchange("/gamma")
    String ask(@RequestBody String body);
  }

  public static void main(String[] args) {
    SpringApplication.run(Service.class, args);
  }

  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<JdkClientHttpRequestFactoryBuilder> http11() {
    return b -> b.withHttpClientCustomizer(c -> c.version(HttpClient.Version.HTTP_1_1));
  }

  /** What @ConcurrencyLimit uses inside, plus a count of those who wait. */
  static class Slots extends ConcurrencyThrottleSupport {
    final AtomicInteger waiting = new AtomicInteger(), used = new AtomicInteger();

    Slots(int limit, long waitMs) {
      setConcurrencyLimit(limit);
      setConcurrencyAccessTimeout(waitMs);
    }

    <T> T with(Callable<T> call) throws Exception {
      waiting.incrementAndGet();
      try {
        beforeAccess();
      } finally {
        waiting.decrementAndGet();
      }
      used.incrementAndGet();
      try {
        return call.call();
      } finally {
        used.decrementAndGet();
        afterAccess();
      }
    }
  }

  record Answer(String name, String status, long ms, String why) {
    @Override
    public String toString() {
      return name + "=" + status + "," + ms + "," + why;
    }
  }

  @RestController
  static class Search {
    final Map<String, Callable<String>> suppliers = new TreeMap<>();
    final Map<String, Slots> slots;
    final RetryTemplate retry;
    final Semaphore entry;
    final long groupMs;
    final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    final MeterRegistry metrics;
    final Map<String, Integer> log = new ConcurrentHashMap<>();

    Search(
        Alpha alpha,
        Beta beta,
        Gamma gamma,
        MeterRegistry metrics,
        @Value("${lab.split:false}") boolean split,
        @Value("${lab.slot-wait:-1}") long wait,
        @Value("${lab.retry-io:false}") boolean retryIo,
        @Value("${lab.group-timeout:3500}") long groupMs,
        @Value("${quotes.max-concurrent:240}") int maxConcurrent) {
      suppliers.put("alpha", alpha::ask);
      suppliers.put("beta", beta::ask);
      suppliers.put("gamma", () -> gamma.ask("search"));
      var one = new Slots(48, wait);
      slots =
          split
              ? Map.of(
                  "alpha",
                  new Slots(16, wait),
                  "beta",
                  new Slots(16, wait),
                  "gamma",
                  new Slots(16, wait))
              : Map.of("alpha", one, "beta", one, "gamma", one);
      retry =
          new RetryTemplate(
              RetryPolicy.builder()
                  .maxRetries(1)
                  .delay(Duration.ofMillis(200))
                  .jitter(Duration.ofMillis(100))
                  .predicate(e -> temporary(e, retryIo))
                  .build());
      entry = new Semaphore(maxConcurrent);
      this.groupMs = groupMs;
      this.metrics = metrics;
    }

    static boolean temporary(Throwable e, boolean retryIo) {
      if (e instanceof HttpServerErrorException) return true;
      return e instanceof ResourceAccessException
          && (retryIo
              || e.getCause() instanceof ConnectException
              || e.getCause() instanceof HttpConnectTimeoutException);
    }

    @GetMapping("/search")
    ResponseEntity<String> search() throws InterruptedException {
      if (!entry.tryAcquire()) return ResponseEntity.status(503).body("");
      try {
        var names = List.copyOf(suppliers.keySet());
        var tasks = names.stream().map(n -> (Callable<Answer>) () -> ask(n)).toList();
        var futures = executor.invokeAll(tasks, groupMs, TimeUnit.MILLISECONDS);
        var lines = new ArrayList<String>();
        for (int i = 0; i < names.size(); i++) {
          var f = futures.get(i);
          lines.add(
              (f.isCancelled()
                      ? new Answer(names.get(i), "FAILED", groupMs, "group timeout")
                      : f.resultNow())
                  .toString());
        }
        return ResponseEntity.ok(String.join("\n", lines));
      } finally {
        entry.release();
      }
    }

    Answer ask(String name) {
      long t = System.nanoTime();
      try {
        retry.execute(() ->
            slots.get(name).with(suppliers.get(name))); // no slot is held between two attempts
        return new Answer(name, "OK", ms(t), "");
      } catch (Exception e) {
        var why = chain(e instanceof RetryException r ? r.getCause() : e);
        log.merge(
            name + "  " + why, 1, Integer::sum); // the log of this service, one line per failure
        return new Answer(
            name,
            e.getCause() instanceof HttpClientErrorException.TooManyRequests
                ? "RATE_LIMITED"
                : "FAILED",
            ms(t),
            why);
      }
    }

    static long ms(long since) {
      return (System.nanoTime() - since) / 1_000_000;
    }

    static String chain(Throwable e) {
      var s = new StringBuilder(e.getClass().getSimpleName());
      var last = e;
      for (var t = e.getCause(); t != null && t != last; t = t.getCause()) {
        s.append(" <- ").append(t.getClass().getSimpleName());
        last = t;
      }
      var m =
          String.valueOf(last.getMessage())
              .replaceAll("\\s+", " ")
              .replace(',', ';')
              .replaceAll("\\d{3,}", "N");
      return s + ": " + (m.length() > 90 ? m.substring(0, 90) + "..." : m);
    }

    /** Everything since the last time: failures in the log, then http.client.requests. */
    @GetMapping("/signals")
    String signals() {
      var lines = new ArrayList<String>();
      new TreeMap<>(log).forEach((k, n) -> lines.add("log     " + n + " x " + k));
      log.clear();
      for (var m :
          metrics.find("http.client.requests").timers().stream()
              .sorted((a, b) -> a.getId().toString().compareTo(b.getId().toString()))
              .toList()) {
        var id = m.getId();
        lines.add(
            "metric  "
                + m.count()
                + " x "
                + id.getTag("uri")
                + " status="
                + id.getTag("status")
                + " exception="
                + id.getTag("exception")
                + " mean="
                + Math.round(m.mean(TimeUnit.MILLISECONDS))
                + "ms");
        metrics.remove((Timer) m);
      }
      return String.join("\n", lines);
    }

    @GetMapping("/cpu")
    long cpuMs() {
      return ((com.sun.management.OperatingSystemMXBean)
                  java.lang.management.ManagementFactory.getOperatingSystemMXBean())
              .getProcessCpuTime()
          / 1_000_000;
    }

    @GetMapping("/slots")
    String slotsNow() {
      return slots.get("beta").used + " used, " + slots.get("beta").waiting + " waiting";
    }
  }
}
