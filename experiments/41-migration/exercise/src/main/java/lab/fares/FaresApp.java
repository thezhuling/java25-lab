package lab.fares;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class FaresApp {
  public static void main(String[] args) {
    SpringApplication.run(FaresApp.class, args);
  }

  /** The partners expect flight_no, not flightNo. */
  @Bean
  ObjectMapper objectMapper() {
    return new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
  }
}
