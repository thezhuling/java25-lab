package lab.ecosystem;

import static lab.ecosystem.Report.*;

import io.swagger.v3.core.jackson.ModelResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One JVM per mode: swagger-core keeps its converters in static fields. */
@SpringBootApplication
@RestController
public class Springdoc {
  record Search(
      @NotNull @Size(min = 3, max = 3) String fromCity,
      LocalDate departDate,
      @Min(1) @Max(9) int adults,
      @Nullable String promoCode) {}

  record Offer(BigDecimal totalPrice, List<String> flightNos, @Nullable String remark) {}

  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @PostMapping("/search")
  Offer search(@RequestBody @Valid Search search) {
    return new Offer(new BigDecimal("980.50"), List.of("CX100"), null);
  }

  /** swagger-core reads the names from this mapper; springdoc picks the bean up. */
  @Bean
  @ConditionalOnProperty(name = "mode", havingValue = "snake-resolver")
  ModelResolver modelResolver(JsonMapper mapper) {
    return new ModelResolver(mapper);
  }

  public static void main(String[] args) throws Exception {
    var mode = args[0];
    var extra =
        switch (mode) {
          case "snake", "snake-resolver" -> "--spring.jackson.property-naming-strategy=SNAKE_CASE";
          case "nullable" ->
              "--springdoc.model-converters.java-nullable-property-customizer.enabled=true";
          default -> "--spring.main.banner-mode=off";
        };
    try (var context =
        SpringApplication.run(Springdoc.class, "--server.port=0", "--mode=" + mode, extra)) {
      var base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port");
      var docs = json(send(HttpRequest.newBuilder(URI.create(base + "/v3/api-docs"))));
      var search = docs.path("components").path("schemas").path("Search");
      var offer = docs.path("components").path("schemas").path("Offer");
      switch (mode) {
        case "snake", "snake-resolver" -> {
          var body = "{\"from_city\":\"HKG\",\"depart_date\":\"2027-03-01\",\"adults\":1}";
          var answer = names(json(post(base, body)));
          var documented = names(offer.path("properties"));
          info(
              "P9",
              "SNAKE_CASE set for Jackson 3"
                  + (mode.equals("snake") ? "" : ", ModelResolver bean with Boot's JsonMapper"),
              () ->
                  (documented.equals(answer) ? "same names: " : "DIFFERENT names: ")
                      + ("document " + documented + ", response " + answer));
        }
        case "nullable" ->
            info(
                "P9",
                "@Nullable with java-nullable-property-customizer.enabled=true",
                () -> "promoCode " + search.path("properties").path("promoCode"));
        default -> {
          need(
              "P9",
              "/v3/api-docs lists the records",
              () -> docs.path("openapi").asString() + " " + names(search.path("properties")),
              x -> search.path("properties").size() == 4 && offer.path("properties").size() == 3);
          need(
              "P9",
              "@NotNull, @Size, @Min and @Max are in the schema",
              () -> "required " + search.path("required") + ", " + search.path("properties"),
              x ->
                  search.path("required").toString().contains("fromCity")
                      && search.at("/properties/fromCity/minLength").asInt() == 3
                      && search.at("/properties/adults/maximum").asInt() == 9);
          need(
              "P9",
              "the constraints of the document are the ones the service enforces, adults=10",
              () ->
                  post(base, "{\"fromCity\":\"HKG\",\"adults\":10}")
                      .replaceAll("(?s)^(\\d+).*", "$1"),
              x -> x.equals("400"));
          need(
              "P9",
              "/swagger-ui/index.html",
              () ->
                  send(HttpRequest.newBuilder(URI.create(base + "/swagger-ui/index.html")))
                      .substring(0, 3),
              x -> x.equals("200"));
          info(
              "P9", "@Nullable by default", () -> search.path("properties").path("promoCode") + "");
          info("P9", "Jackson 2 databind on the classpath", Springdoc::jackson2);
        }
      }
    }
    System.exit(0);
  }

  private static String jackson2() {
    try {
      Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
      return "yes";
    } catch (ClassNotFoundException e) {
      return "no, swagger-core 3 uses Jackson 3 too";
    }
  }

  private static TreeSet<String> names(JsonNode node) {
    return new TreeSet<>(node.propertyNames());
  }

  private static JsonNode json(String answer) {
    if (!answer.startsWith("200")) throw new IllegalStateException(answer);
    return JsonMapper.shared().readTree(answer.substring(4));
  }

  private static String post(String base, String body) throws Exception {
    return send(
        HttpRequest.newBuilder(URI.create(base + "/search"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  private static String send(HttpRequest.Builder request) throws Exception {
    var response = HTTP.send(request.build(), BodyHandlers.ofString());
    return response.statusCode() + " " + response.body();
  }
}
