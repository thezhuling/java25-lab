package lab.limits;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@EnableConfigurationProperties(Limits.class)
public class LimitsApp {
  public static void main(String[] args) {
    SpringApplication.run(LimitsApp.class, args);
  }

  @RestController
  static class LimitsApi {
    private final Limits limits;

    LimitsApi(Limits limits) {
      this.limits = limits;
    }

    /** The checker reads this text: "maxOffers version". */
    @GetMapping("/limits")
    String limits() {
      return limits.maxOffers() + " " + limits.version();
    }
  }
}
