package lab.api.shared;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The same bytecode runs on Boot 2.7.18 (JDK 11) and on Boot 4.2.1 (JDK 25). Prints its port and
 * lives until stdin is closed.
 */
@EnableAutoConfiguration
@Import(PathApp.Api.class)
public class PathApp {
  @RestController
  public static class Api {
    @GetMapping("/quotes/{id}")
    public String quote(@PathVariable("id") long id) {
      return "quote " + id;
    }

    @PostMapping("/quotes")
    public String search(@RequestBody String body) {
      return "search " + body;
    }

    @GetMapping("/airports/{code}")
    public String airport(@PathVariable("code") String code) {
      return "airport " + code;
    }

    @GetMapping("/airlines")
    public String airlines() {
      return "airlines";
    }
  }

  public static void main(String[] args) throws Exception {
    SpringApplication app = new SpringApplication(PathApp.class);
    app.setBannerMode(Banner.Mode.OFF);
    try (ConfigurableApplicationContext context = app.run(args)) {
      System.out.println(
          "PORT "
              + context.getEnvironment().getProperty("local.server.port")
              + " Boot "
              + SpringApplication.class.getPackage().getImplementationVersion()
              + ", Spring "
              + RestController.class.getPackage().getImplementationVersion()
              + ", Java "
              + System.getProperty("java.version"));
      System.in.read();
    }
  }
}
