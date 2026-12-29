package lab.headers;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The service under test: a cache of small objects, or a cache of big arrays. */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(App.Api.class)
class App {
  static final int OFFERS = 30; // per quote
  static final int BODY = 20_000; // bytes, far below the size that G1 treats as humongous

  record Answer(String flightNo, int offers, long cheapest) {}

  @RestController
  static class Api {
    private final Map<Integer, List<Shapes.Offer>> quotes = new ConcurrentHashMap<>();
    private final Map<Integer, byte[]> bodies = new ConcurrentHashMap<>();

    @GetMapping("/ping")
    Answer ping() {
      return new Answer("none", 0, 0);
    }

    @GetMapping("/fill/{what}/{n}")
    int fill(@PathVariable String what, @PathVariable int n) {
      for (int i = 0; i < n; i++)
        if (what.equals("offers")) offers(i);
        else bodies(i);
      return n;
    }

    /** A new answer of a supplier replaces the cached one, so the amount of live data stays. */
    @GetMapping("/offers/{key}")
    Answer offers(@PathVariable int key) {
      var offers = IntStream.range(key, key + OFFERS).mapToObj(Shapes::offer).toList();
      quotes.put(key, offers);
      var best = offers.getFirst();
      for (var o : offers) if (o.price().compareTo(best.price()) < 0) best = o;
      return new Answer(best.flightNo(), offers.size(), best.price().unscaledValue().longValue());
    }

    @GetMapping("/bodies/{key}")
    Answer bodies(@PathVariable int key) {
      var body = new byte[BODY];
      java.util.Arrays.fill(body, (byte) key);
      bodies.put(key, body);
      return new Answer("body", body.length, body[key % BODY]);
    }
  }

  static void run() {
    var context =
        new SpringApplicationBuilder(App.class)
            .properties(
                "server.port=0",
                "server.address=127.0.0.1",
                "server.tomcat.max-keep-alive-requests=-1",
                "spring.main.banner-mode=off",
                "logging.level.root=warn")
            .run();
    System.out.println(
        "PORT " + ((ServletWebServerApplicationContext) context).getWebServer().getPort() + ";");
  }
}
