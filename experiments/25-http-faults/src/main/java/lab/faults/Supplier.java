package lab.faults;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A supplier and the network in front of it. The service only knows the port of the proxy. */
class Supplier implements AutoCloseable {
  static final int NORMAL = 50, STUCK = 5000, PIECE = 200;

  enum Net {
    FORWARDS,
    CLOSES_ON_REQUEST
  }

  // how the supplier answers
  volatile int latency = NORMAL, status = 200;
  volatile boolean drips;

  /** Whom the faults hit, by the start of the path. Everybody else gets a normal answer. */
  volatile String victim = "/";

  /** Answers this many requests with a 503 after 1.9 s, then gets stuck. */
  final AtomicInteger lateErrors = new AtomicInteger(-1);

  volatile Net net = Net.FORWARDS;

  /**
   * What the proxy saw leave the service, and the requests the supplier is working on, by port of
   * the connection.
   */
  final AtomicInteger requests = new AtomicInteger();

  /** The most requests it ever worked on at the same time. */
  final AtomicInteger most = new AtomicInteger();

  private final Set<Integer> working = ConcurrentHashMap.newKeySet();
  private final Set<Connection> open = ConcurrentHashMap.newKeySet();
  private final HttpServer server;
  private final ServerSocket proxy;

  Supplier() throws IOException {
    var here = InetAddress.getByName("127.0.0.1");
    server = HttpServer.create(new InetSocketAddress(here, 0), 1000);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::answer);
    server.start();
    proxy = new ServerSocket(0, 128, here);
    Thread.ofVirtual()
        .start(() -> {
          try {
            while (true) new Connection(proxy.accept());
          } catch (IOException e) {
            /* closed */
          }
        });
  }

  int port() {
    return proxy.getLocalPort();
  }

  private void answer(HttpExchange x) throws IOException {
    int port = x.getRemoteAddress().getPort();
    working.add(port);
    most.accumulateAndGet(working.size(), Math::max);
    try {
      x.getRequestBody().readAllBytes();
      var path = x.getRequestURI().getPath();
      boolean hit = path.startsWith(victim), drip = hit && drips;
      int code = hit ? status : 200;
      if (!hit) sleep(NORMAL);
      else if (lateErrors.get() >= 0) {
        if (lateErrors.getAndDecrement() > 0) {
          code = 503;
          sleep(1900);
        } else {
          lateErrors.set(0);
          sleep(STUCK);
        }
      } else if (!drip) sleep(latency);
      var body = body(path);
      int pieces = drip ? STUCK / PIECE : 0;
      x.getResponseHeaders()
          .set(
              "Content-Type",
              path.startsWith("/gamma/")
                  ? "text/xml;charset=GB18030"
                  : path.endsWith("/search") ? "application/json" : "text/plain");
      if (!drip)
        working.remove(
            port); // before the answer goes out, or the next request could be counted together with
      // this one
      x.sendResponseHeaders(code, pieces + body.length);
      for (int i = 0; i < pieces; i++) {
        x.getResponseBody().write(' ');
        x.getResponseBody().flush();
        sleep(PIECE);
      }
      x.getResponseBody().write(body);
    } finally {
      working.remove(port);
      x.close();
    }
  }

  /** The bodies modern understands, for the exercise check. */
  private static byte[] body(String path) {
    return (switch (path) {
          case "/alpha/search" -> "{\"offers\":[]}";
          case "/beta/search" -> "{\"items\":[]}";
          case "/gamma/soap" ->
              "<soap:Envelope"
                  + " xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><searchResponse"
                  + " xmlns=\"urn:gamma\"></searchResponse></soap:Body></soap:Envelope>";
          default -> "fine";
        })
        .getBytes();
  }

  /** Requests the supplier still works on although the service has closed the connection. */
  int abandoned() {
    var alive = new java.util.HashSet<Integer>();
    for (var c : open) alive.add(c.upstream.getLocalPort());
    return (int) working.stream().filter(p -> !alive.contains(p)).count();
  }

  int working() {
    return working.size();
  }

  int connections() {
    return open.size();
  }

  /**
   * From now on nothing gets through on the connections that exist; new ones are fine. Returns how
   * many.
   */
  int freezeOpen() {
    var hit = hit();
    hit.forEach(c -> c.frozen = true);
    return hit.size();
  }

  /** The next request on a connection that exists is answered with a reset; new ones are fine. */
  int resetOpen() {
    var hit = hit();
    hit.forEach(c -> c.resets = true);
    return hit.size();
  }

  private List<Connection> hit() {
    return open.stream().filter(c -> c.path.startsWith(victim)).toList();
  }

  void closeOpen() {
    open.forEach(Connection::close);
  }

  void heal() {
    victim = "/";
    latency = NORMAL;
    status = 200;
    drips = false;
    lateErrors.set(-1);
    net = Net.FORWARDS;
  }

  private class Connection {
    final Socket client, upstream;
    volatile boolean frozen, resets;
    volatile String path = "";

    Connection(Socket client) throws IOException {
      this.client = client;
      client.setTcpNoDelay(true);
      upstream = new Socket(server.getAddress().getAddress(), server.getAddress().getPort());
      upstream.setTcpNoDelay(true);
      open.add(this);
      Thread.ofVirtual().start(() -> pump(client, upstream, true));
      Thread.ofVirtual().start(() -> pump(upstream, client, false));
    }

    void pump(Socket from, Socket to, boolean request) {
      var buffer = new byte[8192];
      try {
        for (int n; (n = from.getInputStream().read(buffer)) > 0; ) {
          if (request) {
            var words =
                new String(buffer, 0, Math.min(n, 100), StandardCharsets.ISO_8859_1).split(" ", 3);
            if (words[0].equals("GET") || words[0].equals("POST")) {
              path = words[1];
              if (path.startsWith(victim)) requests.incrementAndGet();
            }
          }
          if (frozen) continue;
          if (request && resets) {
            client.setSoLinger(true, 0);
            break;
          }
          if (request && net == Net.CLOSES_ON_REQUEST && path.startsWith(victim)) break;
          to.getOutputStream().write(buffer, 0, n);
        }
      } catch (IOException e) {
        /* one side has gone */
      }
      // the other side of a frozen connection must not notice that this one is over
      if (request || !frozen) close();
    }

    void close() {
      open.remove(this);
      for (var s : List.of(client, upstream))
        try {
          s.close();
        } catch (IOException e) {
          /* closed */
        }
    }
  }

  /** An address where nobody accepts: its queue is full. */
  static class Unreachable implements AutoCloseable {
    final ServerSocket socket = new ServerSocket();
    private final List<Socket> fillers = new ArrayList<>();

    Unreachable() throws IOException {
      socket.bind(new InetSocketAddress("127.0.0.1", 0), 1);
      for (int i = 0; i < 16; i++) {
        var s = new Socket();
        fillers.add(s);
        try {
          s.connect(socket.getLocalSocketAddress(), 100);
        } catch (java.net.SocketTimeoutException e) {
          break;
        }
      }
    }

    @Override
    public void close() throws IOException {
      for (var s : fillers) s.close();
      socket.close();
    }
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(Math.max(0, ms));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() throws IOException {
    proxy.close();
    server.stop(0);
    closeOpen();
  }
}
