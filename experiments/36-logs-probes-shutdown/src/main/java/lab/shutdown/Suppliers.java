package lab.shutdown;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.Executors;

/** The three suppliers of modern, for the exercise check. Every answer takes 300 ms. */
class Suppliers {
  final HttpServer server;

  Suppliers(int port) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 1024);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/alpha/", x -> answer(x, "{\"offers\":[]}", "application/json"));
    server.createContext("/beta/", x -> answer(x, "{\"items\":[]}", "application/json"));
    server.createContext(
        "/gamma/",
        x ->
            answer(
                x,
                "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                    + "<soap:Body><searchResponse xmlns=\"urn:gamma\"></searchResponse></soap:Body>"
                    + "</soap:Envelope>",
                "text/xml;charset=GB18030"));
    server.start();
  }

  static void answer(HttpExchange x, String body, String type) throws IOException {
    x.getRequestBody().readAllBytes();
    try {
      Thread.sleep(300);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(200, body.length());
    x.getResponseBody().write(body.getBytes());
    x.close();
  }
}
