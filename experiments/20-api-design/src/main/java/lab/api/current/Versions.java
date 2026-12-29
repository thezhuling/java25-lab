package lab.api.current;

import java.net.URI;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.accept.StandardApiVersionDeprecationHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.ApiVersionConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

class Versions {
  static final String HEADER = "--spring.mvc.apiversion.use.header=X-API-Version",
      DEFAULT = "--spring.mvc.apiversion.default=1.0";

  @RestController
  static class Quotes {
    @GetMapping(path = "/quote", version = "1.0")
    String v1() {
      return "v1";
    }

    @GetMapping(path = "/quote", version = "2.0")
    String v2() {
      return "v2";
    }

    /** The usual starting point: the old method was there before versions were. */
    @GetMapping("/fare")
    String fareOld() {
      return "no version";
    }

    @GetMapping(path = "/fare", version = "2.0")
    String fareNew() {
      return "v2";
    }

    @GetMapping("/plain")
    String plain() {
      return "plain";
    }
  }

  @RestController
  static class Rules {
    @GetMapping(path = "/rule", version = "1.0")
    String one() {
      return "method 1.0";
    }

    @GetMapping(path = "/rule", version = "1.1+")
    String baseline() {
      return "method 1.1+";
    }

    @GetMapping(path = "/rule", version = "2.0")
    String two() {
      return "method 2.0";
    }
  }

  @RestController
  static class InPath {
    @GetMapping(path = "/{version}/quote", version = "1.0")
    String v1() {
      return "v1";
    }

    @GetMapping(path = "/{version}/quote", version = "2.0")
    String v2() {
      return "v2";
    }

    @GetMapping("/plain")
    String plain() {
      return "plain";
    }
  }

  @EnableAutoConfiguration
  @Import(Quotes.class)
  static class QuotesApp {}

  @EnableAutoConfiguration
  @Import(Rules.class)
  static class RulesApp {}

  @EnableAutoConfiguration
  @Import(InPath.class)
  static class PathVersionApp {}

  @EnableAutoConfiguration
  @Import(InPath.class)
  static class PathPredicateApp implements WebMvcConfigurer {
    @Override
    public void configureApiVersioning(ApiVersionConfigurer c) {
      c.usePathSegment(0, path -> path.pathWithinApplication().value().matches("/v\\d.*"));
    }
  }

  @EnableAutoConfiguration
  @Import(Quotes.class)
  static class DeprecationApp {
    @Bean
    StandardApiVersionDeprecationHandler deprecation() {
      var handler = new StandardApiVersionDeprecationHandler();
      handler
          .configureVersion("1.0")
          .setDeprecationDate(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC))
          .setSunsetDate(ZonedDateTime.of(2027, 7, 1, 0, 0, 0, 0, ZoneOffset.UTC))
          .setDeprecationLink(URI.create("https://example.com/quote-v2"));
      return handler;
    }
  }

  static void rules() throws Exception {
    System.out.println(
        "=== 1 (required) two versions of one endpoint, version in the header X-API-Version");
    System.out.println(
        "/quote has the methods 1.0 and 2.0, /fare has one without a version and 2.0, /plain has no"
            + " versions at all");
    String[] asked = {null, "1.0", "1", "v1", "2.0", "3.0", "abc"};
    System.out.printf("   %-34s %-7s", "", "");
    for (var v : asked) System.out.printf(" %-10s", v == null ? "(none)" : v);
    System.out.println();
    table("only use.header", asked, HEADER);
    table("default=1.0", asked, HEADER, DEFAULT);
    table("required=false, no default", asked, HEADER, "--spring.mvc.apiversion.required=false");

    System.out.println("\n/rule has the methods 1.0, 1.1+ and 2.0");
    for (var supported : new String[] {"", "1.2,2.1"})
      try (var s =
          NewSide.start(RulesApp.class, HEADER, "--spring.mvc.apiversion.supported=" + supported)) {
        for (var v : new String[] {"1.0", "1.1", "1.2", "2.0", "2.1"}) {
          var r = s.get("/rule", "X-API-Version: " + v);
          System.out.printf(
              "P2 supported=%-8s ask %s -> %d %s%n",
              supported, v, r.status, r.status == 200 ? r.body : "");
        }
      }

    System.out.println(
        "\nversion as the first path segment, /plain and /actuator/health do not carry one");
    for (var app : new Class<?>[] {PathVersionApp.class, PathPredicateApp.class})
      try (var s =
          NewSide.start(
              app,
              app == PathVersionApp.class
                  ? "--spring.mvc.apiversion.use.path-segment=0"
                  : "--spring.mvc.apiversion.required=false")) {
        var line = new StringBuilder();
        for (var path :
            new String[] {
              "/v1/quote", "/v2.0/quote", "/v3/quote", "/plain", "/actuator/health", "/nowhere"
            }) line.append("  ").append(path).append(" ").append(s.get(path).status);
        System.out.printf(
            "P3 %-24s%s%n",
            app == PathVersionApp.class ? "use.path-segment=0" : "0, only if /v<digit>", line);
      }

    System.out.println("\ndeprecation of 1.0");
    try (var s = NewSide.start(DeprecationApp.class, HEADER, DEFAULT)) {
      for (var path : new String[] {"/quote", "/plain"})
        for (var v : new String[] {"1.0", "2.0", null}) {
          var h = (v == null ? s.get(path) : s.get(path, "X-API-Version: " + v)).headers;
          System.out.printf(
              "-- %-7s %-7s Deprecation: %s | Sunset: %s | Link: %s%n",
              path, v == null ? "(none)" : v, h.get("Deprecation"), h.get("Sunset"), h.get("Link"));
        }
    }
  }

  static void table(String name, String[] asked, String... properties) throws Exception {
    try (var s = NewSide.start(QuotesApp.class, properties)) {
      for (var path : new String[] {"/quote", "/fare", "/plain", "/nowhere"}) {
        System.out.printf("P1 %-34s %-8s", name, path);
        for (var v : asked) {
          var r = v == null ? s.get(path) : s.get(path, "X-API-Version: " + v);
          System.out.printf(" %-10s", r.status == 200 ? r.body : r.status);
        }
        System.out.println();
      }
    }
  }
}
