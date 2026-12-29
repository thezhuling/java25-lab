package lab.migrate;

import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.util.UriBuilderFactory;

/**
 * The Feign interfaces with every annotation translated one to one, without thinking. Methods
 * ending in 2 are the corrected version.
 */
interface HttpServices {
  String JSON = "application/json", TEXT = "text/plain";

  interface Peer {
    @GetExchange("/search")
    String search(@RequestParam("from") String from, @RequestParam("to") String to);

    @GetExchange(value = "/search", accept = "*/*")
    String search2(
        @RequestParam(name = "from", required = false) String from, @RequestParam("to") String to);

    @PostExchange(value = "/json", contentType = JSON, accept = JSON)
    String json(@RequestBody String body);

    @GetExchange("/list")
    String list(@RequestParam("ids") List<String> ids);

    @GetExchange("/map")
    String map(@RequestParam Map<String, Object> parameters);

    @GetExchange("/null-header")
    String header(@RequestHeader("X-Key") String key);

    @GetExchange(value = "/null-header", accept = "*/*")
    String header2(@RequestHeader(name = "X-Key", required = false) String key);

    @PostExchange(
        value = "/fixed",
        headers = {"Content-Type=text/plain", "charset=UTF-8", "X-List=a,b,a", "X-Time=10:30:00"})
    String fixed(@RequestBody String body);

    @PostExchange(
        value = "/fixed",
        contentType = "text/plain;charset=UTF-8",
        accept = "*/*",
        headers = "X-Time=10:30:00")
    String fixed2(@RequestHeader("X-List") String list, @RequestBody String body);

    @GetExchange("/header")
    String one(@RequestHeader("X-Json") String json);

    @PostExchange(value = "/both", contentType = JSON)
    String both(@RequestHeader Map<String, String> headers, @RequestBody String body);

    @PostExchange(value = "/both", accept = "*/*")
    String both2(@RequestHeader Map<String, String> headers, @RequestBody String body);

    @PostExchange(value = "/bare", contentType = JSON)
    String bare(String body);

    @PostExchange(value = "/bare", contentType = JSON, accept = "*/*")
    String bare2(@RequestBody String body);

    @PostExchange(value = "/text", contentType = TEXT, accept = TEXT)
    String text(@RequestBody String body);

    @PostExchange(value = "/text", contentType = "text/plain;charset=UTF-8", accept = TEXT)
    String text2(@RequestBody String body);

    @PostExchange(value = "/xml", contentType = "application/xml")
    String xml(@RequestBody String body);

    @PostExchange(value = "/xml", contentType = "application/xml;charset=UTF-8", accept = "*/*")
    String xml2(@RequestBody String body);

    /** The Javadoc says that Content-Type is ignored here. */
    @PostExchange(value = "/typed", headers = "Content-Type=text/xml; charset=UTF-8")
    String typed(@RequestBody String body);

    @PostExchange("/untyped")
    String untyped(@RequestBody String body);

    @PostExchange(value = "/form", contentType = "application/x-www-form-urlencoded")
    String form(@RequestParam("a") String a, @RequestParam("b") String b);

    @PostExchange(
        value = "/form?a={a}&b={b}",
        contentType = "application/x-www-form-urlencoded",
        accept = "*/*")
    String form2(@PathVariable("a") String a, @PathVariable("b") String b);

    @PostExchange(value = "/item", contentType = JSON)
    String item(@RequestBody Samples.Item item);

    /** GetExchange has neither contentType nor headers. */
    @HttpExchange(method = "GET", value = "/get-consumes", contentType = JSON, accept = JSON)
    String getConsumes(@RequestParam("a") String a);

    @HttpExchange(method = "GET", value = "/get-body", contentType = JSON)
    String getBody(@RequestBody String body);

    @GetExchange(
        value = "/produces",
        accept = {JSON, TEXT})
    String produces();

    @PostExchange("/empty")
    String empty();

    @GetExchange("/status/404")
    String typed404();

    @GetExchange("/status/404")
    Item object404();

    record Item(Integer id) {}
  }

  /** The address comes with every call. */
  interface Dynamic {
    @GetExchange
    String get(URI uri);

    @GetExchange("/append")
    String append(URI uri);

    @GetExchange(value = "/append", accept = "*/*")
    String append2(UriBuilderFactory base);

    @GetExchange
    String param(URI uri, @RequestParam("b") String b);

    @GetExchange(accept = "*/*")
    String param2(UriBuilderFactory base, @RequestParam("b") String b);

    @PostExchange(contentType = JSON, accept = "*/*")
    ResponseEntity<String> call(
        URI uri, @RequestHeader Map<String, String> headers, @RequestBody String body);

    @PostExchange(accept = "*/*")
    ResponseEntity<String> call2(
        URI uri, @RequestHeader Map<String, String> headers, @RequestBody String body);

    @GetExchange
    ResponseEntity<String> response(URI uri);

    @GetExchange
    ResponseEntity<InputStream> stream(URI uri);

    @GetExchange
    InputStream input(URI uri);

    @GetExchange
    ResponseEntity<byte[]> bytes(URI uri);
  }

  /** The same methods in a group that does not throw. */
  interface Lenient {
    @GetExchange
    ResponseEntity<String> response(URI uri);

    @GetExchange
    Peer.Item object(URI uri);
  }

  interface Signed {
    @PostExchange(value = "/signed", contentType = JSON)
    String signed(@RequestParam("a") String a, @RequestBody String body);
  }

  interface Decoded {
    @GetExchange("/status/422")
    String rejected();
  }

  class Rejected extends RuntimeException {
    Rejected(String message) {
      super(message);
    }
  }

  /** The three calls of legacy. */
  interface Legacy {
    @GetExchange("/alpha/search")
    Samples.Item alpha(
        @RequestParam("from") String from,
        @RequestParam("to") String to,
        @RequestParam("date") String date);

    @GetExchange("/beta/search")
    Samples.Item beta(
        @RequestParam("from") String from,
        @RequestParam("to") String to,
        @RequestParam("date") String date);

    @PostExchange(value = "/gamma/soap", contentType = "application/octet-stream")
    byte[] gamma(@RequestBody byte[] envelope);
  }
}
