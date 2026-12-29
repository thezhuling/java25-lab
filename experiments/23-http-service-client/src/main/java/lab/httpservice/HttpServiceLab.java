package lab.httpservice;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Lesson 23: interfaces as HTTP clients. How a group gets its settings, and what is behind the
 * injected interface.
 */
public class HttpServiceLab {
  public static void main(String[] args) throws Exception {
    String check = System.getenv("LAB_CHECK");
    if (check != null) {
      ModernCheck.run(java.nio.file.Path.of(check));
      return;
    }
    System.setProperty("sun.net.httpserver.nodelay", "true");
    System.out.println(
        "Java "
            + Runtime.version()
            + ", Spring Boot "
            + org.springframework.boot.SpringBootVersion.getVersion());
    try (var peer = new Peer()) {
      System.out.println("\n-- 1 three suppliers, settings by group");
      Groups.run(peer);
      System.out.println("\n-- 2 the proxy");
      Proxies.run(peer);
    }
    System.exit(0);
  }

  /** One small application per case. Nothing is scanned, so the cases do not see each other. */
  static ConfigurableApplicationContext start(Peer peer, Class<?> config, String... properties) {
    return builder(peer, config).run(arguments(properties));
  }

  static SpringApplicationBuilder builder(Peer peer, Class<?> config) {
    return new SpringApplicationBuilder(config)
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .properties("logging.level.root=WARN", "peer.url=" + peer.url);
  }

  static String[] arguments(String... properties) {
    return List.of(properties).stream().map(p -> "--" + p).toArray(String[]::new);
  }

  static void with(
      Peer peer,
      Class<?> config,
      Consumer<ConfigurableApplicationContext> use,
      String... properties) {
    try (var context = start(peer, config, properties)) {
      use.accept(context);
    }
  }

  /** Everything logged while the action runs; only warnings and errors are switched on. */
  static int logged(Runnable action) {
    var console = System.out;
    var buffer = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buffer, true));
    try {
      action.run();
    } finally {
      System.setOut(console);
    }
    return (int) buffer.toString().lines().count();
  }

  /** For a configuration that may be wrong: what the failure says, without its log. */
  static String starts(Peer peer, Class<?> config, String... properties) {
    var seen = new String[1];
    int logged =
        logged(() ->
            seen[0] =
                attempt(() -> {
                  start(peer, config, properties).close();
                  return "starts";
                }));
    return seen[0] + " (" + logged + " lines logged)";
  }

  static String attempt(Callable<?> call) {
    try {
      return String.valueOf(call.call());
    } catch (Exception e) {
      return "throws " + chain(e);
    }
  }

  static String chain(Throwable e) {
    var names = new ArrayList<String>();
    for (var t = e; t != null && names.size() < 5; t = t.getCause())
      names.add(t.getClass().getSimpleName());
    var message = String.valueOf(e.getMessage()).lines().findFirst().orElse("");
    return String.join(" <- ", names)
        + ": "
        + (message.length() > 150 ? message.substring(0, 150) + "..." : message);
  }

  static void line(String id, String what, Object seen) {
    System.out.printf("%-3s %-66s %s%n", id, what, seen);
  }
}
