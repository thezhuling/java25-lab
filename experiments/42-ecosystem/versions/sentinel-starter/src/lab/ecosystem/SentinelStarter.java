package lab.ecosystem;

import static lab.ecosystem.Report.*;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The Spring Cloud Alibaba starter: nothing registered by hand, the rules come from a file. */
@SpringBootApplication
@RestController
public class SentinelStarter {
  private final Prices prices;

  SentinelStarter(Prices prices) {
    this.prices = prices;
  }

  public static void main(String[] args) throws Exception {
    var rules = Files.createTempFile("lesson42-rules", ".json");
    Files.writeString(
        rules,
        """
        [{"resource": "/limited/{id}", "grade": 1, "count": 0},
         {"resource": "price", "grade": 1, "count": 0}]
        """);
    var source = "--spring.cloud.sentinel.datasource.lab.file.";
    var context =
        SpringApplication.run(
            SentinelStarter.class,
            "--server.port=0",
            "--spring.cloud.sentinel.eager=true",
            "--spring.cloud.sentinel.transport.port=" + System.getenv("SENTINEL_PORT"),
            source + "file=" + rules,
            source + "data-type=json",
            source + "rule-type=flow");
    try (context) {
      var port = context.getEnvironment().getProperty("local.server.port");
      need(
          "P9",
          "auto-configured interceptor, rule with count 0 read from a JSON file",
          () -> get(port, "/limited/7"),
          x -> x.toString().startsWith("429"));
      control("P9", "/open/{id} has no rule", () -> get(port, "/open/7"), x -> x.equals("200 7"));
      need(
          "P9",
          "@SentinelResource with a block handler",
          () -> get(port, "/price"),
          x -> x.equals("200 blocked"));
    } finally {
      Files.delete(rules);
    }
    System.exit(0);
  }

  static String get(String port, String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
      var response = client.send(request, BodyHandlers.ofString());
      return response.statusCode() + " " + response.body();
    }
  }

  @GetMapping("/limited/{id}")
  String limited(@PathVariable String id) {
    return id;
  }

  @GetMapping("/open/{id}")
  String open(@PathVariable String id) {
    return id;
  }

  @GetMapping("/price")
  String price() {
    return prices.price();
  }

  @Bean
  static Prices prices() {
    return new Prices();
  }

  public static class Prices {
    @SentinelResource(value = "price", blockHandler = "blocked")
    public String price() {
      return "980";
    }

    public String blocked(BlockException e) {
      return "blocked";
    }
  }
}
