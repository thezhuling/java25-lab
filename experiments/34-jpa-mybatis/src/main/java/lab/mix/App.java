package lab.mix;

import lab.mix.data.Trace;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class App {
  /** The MyBatis starter adds every Interceptor bean. Hibernate has its own Trace, see the yml. */
  @Bean
  Trace trace() {
    return new Trace();
  }
}
