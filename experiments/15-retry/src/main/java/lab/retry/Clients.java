package lab.retry;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.resilience.annotation.Retryable;

/** Ways to call the supplier. Every variant differs from the one before it in one thing. */
@Configuration
@EnableResilientMethods
class Clients {
  static volatile Supplier supplier;

  /** One logical call; counts how many requests it became. */
  static class Call {
    final AtomicInteger requests = new AtomicInteger();

    void send() {
      requests.incrementAndGet();
      supplier.request();
    }
  }

  /** The inner bean: one request. */
  interface Request {
    void send(Call call);
  }

  static class Plain implements Request {
    @Override
    public void send(Call call) {
      call.send();
    }
  }

  static class Limited implements Request {
    @Override
    @ConcurrencyLimit(Supplier.SLOTS)
    public void send(Call call) {
      call.send();
    }
  }

  static class Breaking implements Request {
    final CircuitBreaker breaker =
        CircuitBreaker.of(
            "supplier",
            CircuitBreakerConfig.custom()
                .slidingWindowSize(40)
                .minimumNumberOfCalls(40)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMillis(500))
                .permittedNumberOfCallsInHalfOpenState(10)
                .build());

    @Override
    public void send(Call call) {
      breaker.executeRunnable(call::send);
    }
  }

  /**
   * The outer bean: retries. Two beans, so waiting for a retry does not hold a permit of the inner
   * one.
   */
  interface Client {
    void call(Call call);
  }

  static class Once implements Client {
    final Request request;

    Once(Request request) {
      this.request = request;
    }

    @Override
    public void call(Call call) {
      request.send(call);
    }
  }

  static class Immediate implements Client {
    final Request request;

    Immediate(Request request) {
      this.request = request;
    }

    @Override
    @Retryable(maxRetries = 3, delay = 0)
    public void call(Call call) {
      request.send(call);
    }
  }

  static class Backoff implements Client {
    final Request request;

    Backoff(Request request) {
      this.request = request;
    }

    @Override
    @Retryable(maxRetries = 3, delay = 100, multiplier = 2)
    public void call(Call call) {
      request.send(call);
    }
  }

  /**
   * An open breaker answers at once, retrying that is pointless. The other variants never see this
   * exception.
   */
  static class Jitter implements Client {
    final Request request;

    Jitter(Request request) {
      this.request = request;
    }

    @Override
    @Retryable(
        maxRetries = 3,
        delay = 100,
        multiplier = 2,
        jitter = 100,
        excludes = CallNotPermittedException.class)
    public void call(Call call) {
      request.send(call);
    }
  }

  @Bean
  Plain plain() {
    return new Plain();
  }

  @Bean
  Limited limited() {
    return new Limited();
  }

  @Bean
  Breaking breaking() {
    return new Breaking();
  }

  @Bean
  Client none(Request plain) {
    return new Once(plain);
  }

  @Bean
  Client immediate(Request plain) {
    return new Immediate(plain);
  }

  @Bean
  Client backoff(Request plain) {
    return new Backoff(plain);
  }

  @Bean
  Client jitter(Request plain) {
    return new Jitter(plain);
  }

  @Bean
  Client limit(Request limited) {
    return new Jitter(limited);
  }

  @Bean
  Client breaker(Request breaking) {
    return new Jitter(breaking);
  }
}
