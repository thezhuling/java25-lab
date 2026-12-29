package lab.api.current;

import java.util.stream.Stream;
import lab.api.shared.Raw;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Everything that only exists on Boot 4.2.1. One application context per variant, all on random
 * ports.
 */
class NewSide {
  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "versions" -> Versions.rules();
      case "placements" -> Placements.run();
      case "slashes" -> Slashes.run();
      case "problems" -> Problems.run();
      case "query" -> Queries.run();
      default -> throw new IllegalArgumentException(args[0]);
    }
    System.exit(0);
  }

  static Server start(Class<?> config, String... properties) {
    var app = new SpringApplication(config);
    app.setBannerMode(Banner.Mode.OFF);
    return new Server(
        app.run(
            Stream.concat(
                    Stream.of(
                        "--server.port=0",
                        "--server.address=127.0.0.1",
                        "--logging.level.root=OFF",
                        "--spring.main.log-startup-info=false",
                        "--management.endpoints.web.exposure.include=health",
                        "--spring.jmx.enabled=false"),
                    Stream.of(properties))
                .toArray(String[]::new)));
  }

  record Server(ConfigurableApplicationContext context) implements AutoCloseable {
    int port() {
      return context.getEnvironment().getRequiredProperty("local.server.port", int.class);
    }

    String url() {
      return "http://127.0.0.1:" + port();
    }

    Raw get(String path, String... headers) throws Exception {
      return Raw.send(port(), "GET", path, headers);
    }

    public void close() {
      context.close();
    }
  }

  static String shorten(Raw r) {
    return r.status
        + " "
        + (r.body.length() > 170 ? r.body.substring(0, 170) + "..." : r.body)
            .replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":\"...\"");
  }
}
