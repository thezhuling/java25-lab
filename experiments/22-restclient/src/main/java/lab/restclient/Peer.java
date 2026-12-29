package lab.restclient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** The other side of a call. It is slow in exactly one phase at a time. */
class Peer implements AutoCloseable {
  static final int LATE = 2000, PIECES = 12, GAP = 200, HOLD = 500;

  final HttpServer http;

  /** Its backlog is full, a new connection gets no answer. */
  final ServerSocket full = new ServerSocket();

  /** The kernel accepts the connection, the program never reads: a TLS handshake gets no answer. */
  final ServerSocket silent = new ServerSocket();

  private final List<Socket> fillers = new ArrayList<>();

  Peer() throws IOException {
    http = server("127.0.0.1", 0);
    http.createContext("/ok", x -> answer(x, 200, "text/plain", "ok"));
    http.createContext(
        "/late",
        x -> {
          sleep(LATE);
          answer(x, 200, "text/plain", "ok");
        });
    http.createContext(
        "/hold",
        x -> {
          sleep(HOLD);
          answer(x, 200, "text/plain", "ok");
        });
    http.createContext(
        "/drip",
        x -> {
          x.getResponseHeaders().set("Content-Type", "text/plain");
          x.sendResponseHeaders(200, 0);
          try (var out = x.getResponseBody()) {
            for (int i = 0; i <= PIECES; i++) {
              if (i > 0) sleep(GAP);
              out.write('.');
              out.flush();
            }
          } catch (IOException e) {
            /* the client has gone */
          }
        });
    silent.bind(new InetSocketAddress("127.0.0.1", 0));
    full.bind(new InetSocketAddress("127.0.0.1", 0), 1);
    for (int i = 0; i < 16; i++) {
      var s = new Socket();
      fillers.add(s);
      try {
        s.connect(full.getLocalSocketAddress(), 100);
      } catch (SocketTimeoutException e) {
        break;
      }
    }
  }

  String url(String path) {
    return "http://127.0.0.1:" + http.getAddress().getPort() + path;
  }

  static HttpServer server(String address, int port) throws IOException {
    var s = HttpServer.create(new InetSocketAddress(address, port), 1000);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    s.start();
    return s;
  }

  static void answer(HttpExchange x, int status, String type, String body) throws IOException {
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(status, body.isEmpty() ? -1 : body.length());
    if (!body.isEmpty()) x.getResponseBody().write(body.getBytes());
    x.close();
  }

  /**
   * An internal service, on 127.0.0.1 and ::1 with the same port. Whoever gets here has got
   * through.
   */
  static class Internal implements AutoCloseable {
    final AtomicInteger hits = new AtomicInteger();
    final HttpServer v4 = server("127.0.0.1", 0), v6 = server("::1", v4.getAddress().getPort());
    final int port = v4.getAddress().getPort();

    Internal() throws IOException {
      for (var s : List.of(v4, v6))
        s.createContext(
            "/secret",
            x -> {
              hits.incrementAndGet();
              answer(x, 200, "text/plain", "SECRET");
            });
    }

    @Override
    public void close() {
      v4.stop(0);
      v6.stop(0);
    }
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() throws IOException {
    for (var s : fillers) s.close();
    full.close();
    silent.close();
    http.stop(0);
  }
}
