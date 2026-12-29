package lab.api.current;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lab.api.shared.Raw;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.config.annotation.ProblemDetailsConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

class Problems {
  static final String ENABLED = "--spring.mvc.problemdetails.enabled=true";

  record Search(@NotBlank String from, @Min(1) int adults) {}

  static class SoldOut extends RuntimeException {}

  @RestController
  static class Api {
    @GetMapping("/quotes/{id}")
    Map<String, Object> quote(@PathVariable long id) {
      return Map.of("id", id);
    }

    @PostMapping("/quotes")
    String search(@Valid @RequestBody Search s) {
      return "ok";
    }

    @GetMapping("/boom")
    String boom() {
      throw new IllegalStateException("password of the database is 1234");
    }

    @GetMapping("/sold-out")
    String soldOut() {
      throw new SoldOut();
    }

    @ExceptionHandler
    ProblemDetail handle(SoldOut e) {
      var p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "This fare is sold out");
      p.setProperty("code", "SOLD_OUT");
      return p;
    }
  }

  @EnableAutoConfiguration
  @Import(Api.class)
  static class Plain {}

  @EnableAutoConfiguration
  @Import(Api.class)
  static class RenderAll implements WebMvcConfigurer {
    @Override
    public void configureProblemDetails(ProblemDetailsConfigurer c) {
      c.renderUnhandledExceptions(true);
    }
  }

  /** Declaring one replaces the handler that the property registers. */
  @RestControllerAdvice
  static class Fields extends ResponseEntityExceptionHandler {
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
        MethodArgumentNotValidException e,
        HttpHeaders headers,
        HttpStatusCode status,
        WebRequest request) {
      e.getBody().setProperty("code", "INVALID_ARGUMENT");
      e.getBody()
          .setProperty(
              "errors",
              e.getFieldErrors().stream()
                  .map(f ->
                      Map.of(
                          "field", f.getField(), "message", String.valueOf(f.getDefaultMessage())))
                  .toList());
      return handleExceptionInternal(e, null, headers, status, request);
    }
  }

  @EnableAutoConfiguration
  @Import({Api.class, Fields.class})
  static class WithFields {}

  static void run() throws Exception {
    System.out.println("\n=== error bodies");
    var seen = new LinkedHashMap<String, Map<String, String>>();
    probe(seen, "default", Plain.class);
    probe(seen, "enabled", Plain.class, ENABLED);
    probe(seen, "enabled + renderUnhandled", RenderAll.class, ENABLED);
    probe(seen, "only renderUnhandled", RenderAll.class);
    probe(seen, "own ResponseEntityExceptionHandler", WithFields.class);
    for (var e : seen.entrySet()) {
      System.out.println("P8 " + e.getKey());
      var groups = new LinkedHashMap<String, List<String>>();
      e.getValue()
          .forEach((variant, answer) ->
              groups.computeIfAbsent(answer, _ -> new java.util.ArrayList<>()).add(variant));
      groups.forEach((answer, variants) ->
          System.out.printf(
              "     [%s]%n        %s%n",
              variants.size() == 5 ? "all" : String.join(" | ", variants), answer));
    }
    envelope();
  }

  static void probe(
      Map<String, Map<String, String>> seen, String variant, Class<?> app, String... properties)
      throws Exception {
    var all =
        java.util.stream.Stream.concat(
                java.util.stream.Stream.of(properties),
                java.util.stream.Stream.of(Versions.HEADER, Versions.DEFAULT))
            .toArray(String[]::new);
    String json = "Content-Type: application/json", accept = "Accept: application/json";
    try (var s = NewSide.start(app, all)) {
      add(
          seen,
          variant,
          "validation fails",
          s,
          "POST",
          "/quotes",
          json,
          accept,
          "body: {\"from\":\"\",\"adults\":0}");
      add(seen, variant, "broken JSON", s, "POST", "/quotes", json, accept, "body: {\"from\":");
      add(seen, variant, "GET /quotes/abc", s, "GET", "/quotes/abc", accept);
      add(seen, variant, "unknown path", s, "GET", "/nowhere", accept);
      add(seen, variant, "wrong method", s, "DELETE", "/quotes/1", accept);
      add(
          seen,
          variant,
          "unsupported version",
          s,
          "GET",
          "/quotes/1",
          accept,
          "X-API-Version: 9.0");
      add(seen, variant, "RuntimeException", s, "GET", "/boom", accept);
      add(seen, variant, "@ExceptionHandler returns ProblemDetail", s, "GET", "/sold-out", accept);
      add(seen, variant, "refused by Tomcat (%2F)", s, "GET", "/quotes%2F1", accept);
    }
  }

  static void add(
      Map<String, Map<String, String>> seen,
      String variant,
      String what,
      NewSide.Server s,
      String method,
      String path,
      String... extra)
      throws Exception {
    var r = Raw.send(s.port(), method, path, extra);
    var body =
        r.type().startsWith("text/html")
            ? r.body.substring(0, 40) + "..."
            : r.body.replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\":\"...\"");
    seen.computeIfAbsent(what, _ -> new LinkedHashMap<>())
        .put(variant, r.status + " " + r.type() + " " + body);
  }

  // --- {code, msg, data}

  record Envelope(int code, String msg, @Nullable Object data) {}

  @RestControllerAdvice
  static class Status200 {
    @ExceptionHandler
    Envelope any(IllegalStateException e) {
      return new Envelope(50001, "internal error", null);
    }
  }

  @RestControllerAdvice
  static class Status500 {
    @ExceptionHandler
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    Envelope any(IllegalStateException e) {
      return new Envelope(50001, "internal error", null);
    }
  }

  /** What many shared libraries do: put every body into the envelope. */
  @RestControllerAdvice
  static class WrapEverything implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter p, Class c) {
      return !p.getParameterType().equals(String.class);
    }

    @Override
    public Object beforeBodyWrite(
        @Nullable Object body,
        MethodParameter p,
        MediaType type,
        Class c,
        ServerHttpRequest q,
        ServerHttpResponse r) {
      return body instanceof Envelope ? body : new Envelope(0, "ok", body);
    }
  }

  @EnableAutoConfiguration
  @Import({Api.class, Status200.class})
  static class App200 {}

  @EnableAutoConfiguration
  @Import({Api.class, Status500.class})
  static class App500 {}

  @EnableAutoConfiguration
  @Import({Api.class, WrapEverything.class})
  static class AppWrap {}

  static void envelope() throws Exception {
    System.out.println("\nthe same failure (GET /boom), three ways to say it");
    for (var app : List.of(App200.class, App500.class, RenderAll.class))
      try (var s = NewSide.start(app)) {
        String client;
        try {
          client =
              "no exception, body "
                  + RestClient.create(s.url()).get().uri("/boom").retrieve().body(String.class);
        } catch (RestClientResponseException e) {
          client = e.getClass().getSimpleName() + ", body " + e.getResponseBodyAsString();
        }
        var timer =
            s.context()
                .getBean(MeterRegistry.class)
                .find("http.server.requests")
                .tag("uri", "/boom")
                .timer();
        var id = timer.getId();
        System.out.printf(
            "-- %-10s RestClient: %s%n              http.server.requests: status=%s outcome=%s"
                + " exception=%s error=%s%n",
            app.getSimpleName(),
            client,
            id.getTag("status"),
            id.getTag("outcome"),
            id.getTag("exception"),
            id.getTag("error"));
      }
    System.out.println(
        "a ResponseBodyAdvice that wraps everything, with problem details switched on");
    try (var s = NewSide.start(AppWrap.class, ENABLED)) {
      for (var path : List.of("/quotes/1", "/quotes/abc", "/sold-out", "/actuator/health")) {
        var r = s.get(path, "Accept: application/json");
        System.out.printf("-- %-18s %d %s %s%n", path, r.status, r.type(), r.body);
      }
    }
  }
}
