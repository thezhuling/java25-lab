package lab.queries.data;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
public class App {
  private static int databases;

  /**
   * A context with its own in-memory database and 10 quotes, each with 3 offers, 2 remarks and 2
   * tags.
   */
  public static ConfigurableApplicationContext start(String... properties) {
    var all =
        new ArrayList<>(
            List.of(
                "--spring.datasource.url="
                    + System.getProperty("lab.url", "jdbc:h2:mem:db" + databases++)));
    for (var p : properties) all.add("--" + p);
    var context = new SpringApplicationBuilder(App.class).run(all.toArray(String[]::new));
    var quotes = context.getBean(Quotes.class);
    for (int i = 1; i <= 10; i++) quotes.save(new Quote(i));
    return context;
  }
}
