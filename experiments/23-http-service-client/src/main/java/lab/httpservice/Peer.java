package lab.httpservice;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Three fake suppliers with the wire formats of mock-supplier, plus a few endpoints that say what
 * they received.
 */
class Peer implements AutoCloseable {
  static final Charset GB18030 = Charset.forName("GB18030");
  static final int SLOW = 800;

  final HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1000);
  final String url = "http://127.0.0.1:" + http.getAddress().getPort();
  final List<String> requests = new CopyOnWriteArrayList<>();
  final Set<Integer> connections = ConcurrentHashMap.newKeySet();

  Peer() throws IOException {
    http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    http.createContext(
        "/",
        x -> {
          requests.add(x.getRequestMethod() + " " + x.getRequestURI());
          connections.add(x.getRemoteAddress().getPort());
          var path = x.getRequestURI().getPath();
          var body = x.getRequestBody().readAllBytes();
          if (path.endsWith("/alpha/search")) {
            answer(
                x,
                200,
                "application/json",
                "{\"offers\":[{\"flightNo\":\"XA1\",\"carrier\":\"示例航空\",\"price\":800.00}]}");
          } else if (path.endsWith("/beta/search")) {
            answer(
                x,
                200,
                "application/json",
                "{\"items\":[{\"flight\":\"XB1\",\"airline\":\"Demo Air"
                    + " 北\",\"amountCents\":90000}]}");
          } else if (path.endsWith("/gamma/soap")) {
            gamma(x, new String(body, GB18030));
          } else if (path.endsWith("/slow")) {
            try {
              Thread.sleep(SLOW);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            answer(x, 200, "text/plain", "ok");
          } else if (path.contains("/status/")) {
            int status = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
            x.getResponseHeaders().set("X-Request-Id", "r-" + status);
            answer(
                x,
                status,
                "application/json",
                status == 204 ? "" : "{\"flightNo\":\"S" + status + "\"}");
          } else {
            answer(x, 200, "text/plain", path + " X-From=" + x.getRequestHeaders().get("X-From"));
          }
        });
    http.start();
  }

  /** The agency name arrives garbled when the caller encodes with another charset. */
  private static void gamma(HttpExchange x, String request) throws IOException {
    if (!request.contains("<agency>演示旅行社</agency>")) {
      answer(x, 500, "text/xml", "<fault>unknown agency</fault>");
      return;
    }
    answer(
        x,
        200,
        "text/xml;charset=GB18030",
        "<Envelope"
            + " xmlns=\"urn:gamma\"><fare><flightNo>XG1</flightNo><carrier>蓝天航空(測試)</carrier></fare></Envelope>");
  }

  static void answer(HttpExchange x, int status, String type, String body) {
    var bytes = body.getBytes(type.contains("GB18030") ? GB18030 : StandardCharsets.UTF_8);
    x.getResponseHeaders().set("Content-Type", type);
    try {
      x.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      if (bytes.length > 0) x.getResponseBody().write(bytes);
    } catch (IOException e) {
      /* the caller has gone */
    }
    x.close();
  }

  @Override
  public void close() {
    http.stop(0);
  }
}
