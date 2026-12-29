package lab.migrate;

import feign.Response;
import feign.codec.ErrorDecoder;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** The same source is compiled for Boot 2.7 and for Boot 4.2. */
interface FeignPeers {
  String JSON = "application/json", TEXT = "text/plain";

  @FeignClient(name = "peer", url = "${peer.url}")
  interface Peer {
    @GetMapping("/search")
    String search(@RequestParam("from") String from, @RequestParam("to") String to);

    @PostMapping(value = "/json", consumes = JSON, produces = JSON)
    String json(@RequestBody String body);

    @GetMapping("/list")
    String list(@RequestParam("ids") List<String> ids);

    @GetMapping("/map")
    String map(@RequestParam Map<String, Object> parameters);

    @GetMapping("/null-header")
    String header(@RequestHeader("X-Key") String key);

    @PostMapping(
        value = "/fixed",
        headers = {"Content-Type=text/plain", "charset=UTF-8", "X-List=a,b,a", "X-Time=10:30:00"})
    String fixed(@RequestBody String body);

    @GetMapping("/header")
    String one(@RequestHeader("X-Json") String json);

    @PostMapping(value = "/both", consumes = JSON)
    String both(@RequestHeader Map<String, String> headers, @RequestBody String body);

    @PostMapping(value = "/bare", consumes = JSON)
    String bare(String body);

    @PostMapping(value = "/text", consumes = TEXT, produces = TEXT)
    String text(@RequestBody String body);

    @PostMapping(value = "/xml", consumes = "application/xml")
    String xml(@RequestBody String body);

    @PostMapping(value = "/typed", headers = "Content-Type=text/xml; charset=UTF-8")
    String typed(@RequestBody String body);

    @PostMapping("/untyped")
    String untyped(@RequestBody String body);

    @PostMapping(value = "/form", consumes = "application/x-www-form-urlencoded")
    String form(@RequestParam("a") String a, @RequestParam("b") String b);

    @PostMapping(value = "/item", consumes = JSON)
    String item(@RequestBody Samples.Item item);

    @GetMapping(value = "/get-consumes", consumes = JSON, produces = JSON)
    String getConsumes(@RequestParam("a") String a);

    @GetMapping(value = "/get-body", consumes = JSON)
    String getBody(@RequestBody String body);

    @GetMapping(
        value = "/produces",
        produces = {JSON, TEXT})
    String produces();

    @PostMapping("/empty")
    String empty();

    @GetMapping("/status/404")
    String typed404();
  }

  /** The address comes with every call. */
  @FeignClient(name = "dynamic", url = "EMPTY")
  interface Dynamic {
    @GetMapping
    String get(URI uri);

    @GetMapping("/append")
    String append(URI uri);

    @GetMapping
    String param(URI uri, @RequestParam("b") String b);

    @PostMapping(consumes = JSON, produces = "*/*")
    Response call(URI uri, @RequestHeader Map<String, String> headers, @RequestBody String body);

    @GetMapping
    Response response(URI uri);

    @GetMapping
    ResponseEntity<String> entity(URI uri);
  }

  @FeignClient(name = "signed", url = "${peer.url}", configuration = Signing.class)
  interface Signed {
    @PostMapping(value = "/signed", consumes = JSON)
    String signed(@RequestParam("a") String a, @RequestBody String body);
  }

  class Signing {
    @Bean
    feign.RequestInterceptor signing() {
      return t -> t.header("X-Signed", t.method() + " " + t.url() + " " + t.body().length);
    }
  }

  @FeignClient(name = "decoded", url = "${peer.url}", configuration = Decoding.class)
  interface Decoded {
    @GetMapping("/status/422")
    String rejected();
  }

  class Decoding {
    @Bean
    ErrorDecoder errors() {
      return (method, response) -> new Rejected("rejected with " + response.status());
    }
  }

  class Rejected extends RuntimeException {
    Rejected(String message) {
      super(message);
    }
  }

  interface Alpha {
    @GetMapping("/alpha/search")
    Samples.Item search(
        @RequestParam("from") String from,
        @RequestParam("to") String to,
        @RequestParam("date") String date);
  }

  interface Beta {
    @GetMapping("/beta/search")
    Samples.Item search(
        @RequestParam("from") String from,
        @RequestParam("to") String to,
        @RequestParam("date") String date);
  }

  /** Copies of the three interfaces of legacy. */
  @FeignClient(name = "alpha", url = "${peer.url}")
  interface LegacyAlpha extends Alpha {}

  @FeignClient(name = "beta", url = "${peer.url}")
  interface LegacyBeta extends Beta {}

  @FeignClient(name = "gamma", url = "${peer.url}")
  interface LegacyGamma {
    @PostMapping(value = "/gamma/soap", consumes = "application/octet-stream")
    byte[] call(@RequestBody byte[] envelope);
  }

  /** Needs circuitbreaker.enabled, or the fallbackFactory is ignored. */
  @FeignClient(name = "guarded", url = "EMPTY", fallbackFactory = Causes.class)
  interface Guarded {
    @GetMapping
    String error(URI uri);

    @GetMapping
    String dead(URI uri);

    @GetMapping
    String late(URI uri);

    @GetMapping
    String slow(URI uri);

    @GetMapping
    String open(URI uri);
  }

  class Causes implements FallbackFactory<Guarded> {
    @Override
    public Guarded create(Throwable cause) {
      String seen = "fallback got " + Samples.chain(cause);
      return new Guarded() {
        @Override
        public String error(URI uri) {
          return seen;
        }

        @Override
        public String dead(URI uri) {
          return seen;
        }

        @Override
        public String late(URI uri) {
          return seen;
        }

        @Override
        public String slow(URI uri) {
          return seen;
        }

        @Override
        public String open(URI uri) {
          return seen;
        }
      };
    }
  }
}
