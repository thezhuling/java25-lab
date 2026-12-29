package lab.shutdown;

import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The service that gets restarted. Lines starting with "W" and "T" are read by the parent. */
@SpringBootApplication
@RestController
public class App {
  public static void main(String[] args) {
    SpringApplication.run(App.class, args);
  }

  @GetMapping("/work")
  String get(@RequestParam int ms, @RequestParam(defaultValue = "") String r)
      throws InterruptedException {
    return work("GET", ms, r);
  }

  @PostMapping("/work")
  String post(@RequestParam int ms, @RequestParam(defaultValue = "") String r)
      throws InterruptedException {
    return work("POST", ms, r);
  }

  private String work(String method, int ms, String r) throws InterruptedException {
    if (!r.isEmpty()) System.out.println("W " + r + " " + method);
    Thread.sleep(ms);
    return "ok";
  }

  /** One error, with a trace id in the MDC and two pairs of its own. */
  @GetMapping("/boom")
  String boom() {
    MDC.put("traceId", "0af7651916cd43dd8448eb211c80319c");
    try {
      var cause = new java.net.ConnectException("Connection refused");
      LoggerFactory.getLogger("lab.quote")
          .atError()
          .addKeyValue("supplier", "beta")
          .addKeyValue("order.id", 42)
          .setCause(new IllegalStateException("beta failed", cause))
          .log("search failed");
    } finally {
      MDC.clear();
    }
    return "logged";
  }

  /** The same key in the MDC and as a pair. */
  @GetMapping("/twice")
  String twice() {
    MDC.put("supplier", "alpha");
    try {
      LoggerFactory.getLogger("lab.quote")
          .atError()
          .addKeyValue("supplier", "beta")
          .log("supplier is given twice");
    } finally {
      MDC.clear();
    }
    return "logged";
  }

  /** A slow start: the port is open before this runs. */
  @Bean
  ApplicationRunner warmUp(@Value("${lab.startup-ms:0}") long ms) {
    return _ -> Thread.sleep(ms);
  }

  // What happens when, during the shutdown.

  private static void at(String what) {
    System.out.println("T " + what);
  }

  @EventListener
  void availability(AvailabilityChangeEvent<?> e) {
    at("availability is " + e.getState());
  }

  @EventListener
  void closed(ContextClosedEvent e) {
    if (e.getApplicationContext().getParent() == null) at("ContextClosedEvent");
  }

  @Bean
  Phase first() {
    return new Phase("bean in the default phase stops", SmartLifecycle.DEFAULT_PHASE);
  }

  @Bean
  Phase last() {
    return new Phase("bean in phase 0 stops", 0);
  }

  @Bean
  AutoCloseable pool() {
    return () -> at("singletons are destroyed, connection pools for example");
  }

  static class Phase implements SmartLifecycle {
    final String what;
    final int phase;
    volatile boolean running;

    Phase(String what, int phase) {
      this.what = what;
      this.phase = phase;
    }

    @Override
    public void start() {
      running = true;
    }

    @Override
    public void stop() {
      running = false;
      at(what);
    }

    @Override
    public boolean isRunning() {
      return running;
    }

    @Override
    public int getPhase() {
      return phase;
    }
  }
}
