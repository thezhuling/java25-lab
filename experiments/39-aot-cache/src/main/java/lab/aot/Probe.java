package lab.aot;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** A small Spring context that starts and ends at once, enough to see where classes come from. */
@Configuration
class Probe {
  /** One experiment changes this byte in the jar. */
  static String version() {
    return "version-1";
  }

  @Bean
  Runnable print() {
    return () -> System.out.println("PROBE " + version());
  }

  static void run() {
    try (var context = new AnnotationConfigApplicationContext(Probe.class)) {
      context.getBean(Runnable.class).run();
    }
  }
}
