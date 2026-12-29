package lab.migrate;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;
import org.springframework.web.util.DefaultUriBuilderFactory;

/** Client C, in a child JVM of its own like the two Feign ones. No Spring Cloud here. */
public class HttpServiceMain {
  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(
      group = "peer",
      types = {HttpServices.Peer.class, HttpServices.Legacy.class})
  @ImportHttpServices(group = "dynamic", types = HttpServices.Dynamic.class)
  @ImportHttpServices(group = "lenient", types = HttpServices.Lenient.class)
  @ImportHttpServices(group = "signed", types = HttpServices.Signed.class)
  @ImportHttpServices(group = "decoded", types = HttpServices.Decoded.class)
  static class App {
    @Bean
    ClientHttpRequestFactoryBuilder<?> jdk() {
      return ClientHttpRequestFactoryBuilder.jdk()
          .withHttpClientCustomizer(b -> b.version(HttpClient.Version.HTTP_1_1));
    }

    @Bean
    RestClientHttpServiceGroupConfigurer groups() {
      return groups -> {
        groups
            .filterByName("lenient")
            .forEachClient((g, b) ->
                b.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {}));
        groups
            .filterByName("decoded")
            .forEachClient((g, b) ->
                b.defaultStatusHandler(
                    HttpStatusCode::isError,
                    (request, response) -> {
                      throw new HttpServices.Rejected(
                          "rejected with " + response.getStatusCode().value());
                    }));
        groups
            .filterByName("signed")
            .forEachClient((g, b) ->
                b.requestInterceptor((request, body, next) -> {
                  var uri = request.getURI();
                  request
                      .getHeaders()
                      .set(
                          "X-Signed",
                          request.getMethod()
                              + " "
                              + uri.getRawPath()
                              + "?"
                              + uri.getRawQuery()
                              + " "
                              + body.length);
                  return next.execute(request, body);
                }));
      };
    }
  }

  /** What Feign has a switch for: requests above 2048 bytes are compressed. */
  @Configuration
  static class Gzip {
    @Bean
    RestClientHttpServiceGroupConfigurer gzip() {
      return groups ->
          groups
              .filterByName("peer")
              .forEachClient((g, b) ->
                  b.requestInterceptor((request, body, next) -> {
                    if (body.length <= 2048) return next.execute(request, body);
                    var zipped = new ByteArrayOutputStream();
                    try (var out = new GZIPOutputStream(zipped)) {
                      out.write(body);
                    }
                    request.getHeaders().set(HttpHeaders.CONTENT_ENCODING, "gzip");
                    request.getHeaders().setContentLength(zipped.size());
                    return next.execute(request, zipped.toByteArray());
                  }));
    }
  }

  static final String URL = System.getProperty("peer.url");
  static ConfigurableApplicationContext app;

  static ConfigurableApplicationContext start(Class<?>... config) {
    return new SpringApplicationBuilder(config)
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .properties("logging.level.root=ERROR")
        .properties(
            List.of("peer", "signed", "decoded").stream()
                .map(g -> "spring.http.serviceclient." + g + ".base-url=" + URL)
                .toArray(String[]::new))
        .run();
  }

  public static void main(String[] args) throws Exception {
    app = start(App.class);
    System.out.println("R ready");
    var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    for (String line; (line = in.readLine()) != null; ) {
      String answer;
      try {
        answer = String.valueOf(run(line));
      } catch (Throwable e) {
        answer = "throws " + Samples.chain(e);
      }
      System.out.println("R " + answer.replace('\n', ' '));
    }
    System.exit(0);
  }

  static URI uri(String rest) {
    return URI.create(URL + rest);
  }

  /** "name+" is the corrected version of "name". */
  static Object run(String name) throws Exception {
    var peer = app.getBean(HttpServices.Peer.class);
    var dynamic = app.getBean(HttpServices.Dynamic.class);
    var lenient = app.getBean(HttpServices.Lenient.class);
    var legacy = app.getBean(HttpServices.Legacy.class);
    return switch (name) {
      case "search" -> peer.search("HKG", "TPE");
      case "search+" -> peer.search2("HKG", "TPE");
      case "json" -> peer.json(Samples.TEXT);
      case "list" -> peer.list(List.of("x", "y", "x"));
      case "map" -> peer.map(Samples.parameters());
      case "value" -> peer.search(Samples.ODD, "TPE");
      case "null-param" -> peer.search(null, "TPE");
      case "null-param+" -> peer.search2(null, "TPE");
      case "null-header" -> peer.header(null);
      case "null-header+" -> peer.header2(null);
      case "null-body" -> peer.json(null);
      case "uri-append" -> dynamic.append(uri("/base"));
      case "uri-append+" -> dynamic.append2(new DefaultUriBuilderFactory(URL + "/base"));
      case "uri-encoded" -> dynamic.get(uri("/a%20b/c%2Fd/%E4%B8%AD?sign=x%2By%3D&t=1%202"));
      case "uri-plus" -> dynamic.get(uri("/plus?t=1+2"));
      case "uri-keys" -> dynamic.get(uri("/keys?b=1&a=1&b=2&flag&empty="));
      case "uri-slash" -> dynamic.get(uri("/slash/"));
      case "uri-param" -> dynamic.param(uri("/param?a=1"), Samples.ODD);
      case "uri-param+" ->
          dynamic.param2(new DefaultUriBuilderFactory(URL + "/param?a=1"), Samples.ODD);
      case "uri-call" ->
          dynamic.call(uri("/call?a=1"), Samples.headers(), Samples.TEXT).getStatusCode().value();
      case "uri-call+" ->
          dynamic.call2(uri("/call?a=1"), Samples.headers(), Samples.TEXT).getStatusCode().value();
      case "fixed-headers" -> peer.fixed("x");
      case "fixed-headers+" -> peer.fixed2("a,b,a", "x");
      case "json-header" -> peer.one(Samples.JSON_HEADER);
      case "braces-header" -> peer.one("{token}");
      case "both-types" -> peer.both(Samples.headers(), Samples.TEXT);
      case "both-types+" -> peer.both2(Samples.headers(), Samples.TEXT);
      case "bare" -> peer.bare(Samples.TEXT);
      case "bare+" -> peer.bare2(Samples.TEXT);
      case "text" -> peer.text("测试");
      case "text+" -> peer.text2("测试");
      case "xml" -> peer.xml("<a>测试</a>");
      case "xml+" -> peer.xml2("<a>测试</a>");
      case "typed" -> peer.typed("<a>测试</a>");
      case "untyped" -> peer.untyped("测试");
      case "form" -> peer.form("1 2", "中");
      case "form+" -> peer.form2("1 2", "中");
      case "item" -> peer.item(new Samples.Item());
      case "get-consumes" -> peer.getConsumes("1");
      case "get-body" -> peer.getBody(Samples.TEXT);
      case "produces" -> peer.produces();
      case "empty-post" -> peer.empty();
      case "signed" -> app.getBean(HttpServices.Signed.class).signed("1 2", Samples.TEXT);
      case "alpha" -> legacy.alpha("HKG", "TPE", "2027-03-01").id;
      case "beta" -> legacy.beta("HKG", "TPE", "2027-03-01").id;
      case "gamma" -> legacy.gamma(Samples.soap()).length;

      case "404" -> response(dynamic.response(uri("/status/404")));
      case "500" -> response(dynamic.response(uri("/status/500")));
      case "404+" -> response(lenient.response(uri("/status/404")));
      case "500+" -> response(lenient.response(uri("/status/500")));
      case "404-entity" -> dynamic.response(uri("/status/404")).getStatusCode();
      case "404-typed" -> peer.typed404();
      case "404-object+" -> lenient.object(uri("/status/404"));
      case "decoder" -> app.getBean(HttpServices.Decoded.class).rejected();
      case "stream" -> {
        try (var body = dynamic.stream(uri("/stream")).getBody()) {
          yield Streams.read(body);
        }
      }
      case "stream-plain+" -> {
        try (var body = dynamic.input(uri("/stream"))) {
          yield Streams.read(body);
        }
      }
      case "stream-bytes" ->
          Streams.read(new java.io.ByteArrayInputStream(dynamic.bytes(uri("/stream")).getBody()));
      case "endless-open" -> {
        InputStream body = dynamic.stream(uri("/endless")).getBody();
        body.read();
        Streams.held = body;
        yield "read one byte, not closed";
      }
      case "endless-close" -> {
        try (var body = dynamic.stream(uri("/endless")).getBody()) {
          body.read();
          yield "read one byte, closed";
        }
      }

      case "client" ->
          Samples.name(app.getBean(ClientHttpRequestFactoryBuilder.class).build().getClass());
      case "compressed" -> peer.json(Samples.big());
      case "compressed+" -> {
        try (var c = start(App.class, Gzip.class)) {
          yield c.getBean(HttpServices.Peer.class).json(Samples.big());
        }
      }
      case "timeouts" -> {
        var s = app.getBean(HttpClientSettings.class);
        yield "connect " + s.connectTimeout() + ", read " + s.readTimeout();
      }
      default -> throw new IllegalArgumentException(name);
    };
  }

  static String response(ResponseEntity<String> r) {
    return "returns status " + r.getStatusCode().value() + ", body " + r.getBody();
  }
}
