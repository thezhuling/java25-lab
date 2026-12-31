package lab.upgrade;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.Executors;

/** One slow body, the same client class on 25 and on 27. */
class Timeouts {
  static final int PIECES = 12, GAP = 200;

  static void run() throws Exception {
    Main.title("HttpRequest.timeout(1 s), headers at once, body in " + PIECES * GAP + " ms");
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      server.setExecutor(threads);
      server.createContext(
          "/",
          exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
              for (int i = 0; i < PIECES; i++) {
                body.write('x');
                body.flush();
                Thread.sleep(GAP);
              }
            } catch (IOException | InterruptedException e) {
              // the client has given up
            }
          });
      server.start();
      var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
      for (var jdk : List.of(Child.OLD, Child.NEW))
        Child.main(jdk, List.of(), TimeoutChild.class, url)
            .answers()
            .forEach(l -> System.out.println("P9 " + l));
      server.stop(0);
    }
  }
}
