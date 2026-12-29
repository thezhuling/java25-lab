package lab.observability;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Three fake suppliers in this process. They only write down the trace header they got, they send
 * no spans.
 */
class Suppliers implements AutoCloseable {
  record Call(String path, String traceparent) {
    String traceId() {
      return traceparent == null ? "none" : traceparent.split("-")[1];
    }

    /** The last field is a bit set: 1 is "sampled", 2 is "the trace id is random". */
    boolean sampled() {
      return traceparent != null && (Integer.parseInt(traceparent.split("-")[3], 16) & 1) == 1;
    }
  }

  final List<Call> calls = new CopyOnWriteArrayList<>();
  final Map<String, Integer> latency;
  private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  final String url = "http://127.0.0.1:" + server.getAddress().getPort();

  /** Bodies are the ones modern understands, gamma speaks SOAP. */
  Suppliers(Map<String, Integer> latency) throws java.io.IOException {
    this.latency = latency;
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        x -> {
          x.getRequestBody().readAllBytes();
          var path = x.getRequestURI().getPath();
          calls.add(new Call(path, x.getRequestHeaders().getFirst("traceparent")));
          var name = path.split("/")[1];
          try {
            Thread.sleep(this.latency.getOrDefault(name, 0));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          var body =
              switch (name) {
                case "gamma" ->
                    "<soap:Envelope"
                        + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                        + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>";
                case "beta" -> "{\"items\":[]}";
                default -> "{\"offers\":[]}";
              };
          x.getResponseHeaders()
              .set(
                  "Content-Type",
                  name.equals("gamma") ? "text/xml;charset=GB18030" : "application/json");
          x.sendResponseHeaders(200, body.length());
          x.getResponseBody().write(body.getBytes());
          x.close();
        });
    server.start();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
