package lab.webflux;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/// The slow service behind the one under test. On plain sockets, because only then it can tell when
/// its caller leaves: it reads from the connection while it waits.
///
/// ```
/// GET /wait?ms=300&id=a   answers after 300 ms
/// GET /hold               answers when release() is called
/// ```
class Upstream implements AutoCloseable {
  /** How one call ended, times in ms since 1970. */
  record Call(long start, long end, boolean callerLeft) {}

  final Map<String, Call> calls = new ConcurrentHashMap<>();
  final AtomicInteger holding = new AtomicInteger();
  private volatile CountDownLatch gate = new CountDownLatch(1);
  private final ServerSocket server = new ServerSocket(0, 4096, InetAddress.getLoopbackAddress());

  Upstream() throws IOException {
    Thread.ofPlatform().daemon().start(this::accept);
  }

  int port() {
    return server.getLocalPort();
  }

  private void accept() {
    while (true) {
      try {
        var s = server.accept();
        Thread.startVirtualThread(() -> serve(s));
      } catch (IOException e) {
        if (server.isClosed()) return;
      }
    }
  }

  private void serve(Socket s) {
    try (s) {
      s.setTcpNoDelay(true);
      s.setSoLinger(true, 0); // no TIME_WAIT, thousands of connections come and go
      var in = new BufferedInputStream(s.getInputStream(), 512);
      for (String request; (request = head(in)) != null; ) {
        var target = request.split(" ", 3)[1];
        if (target.startsWith("/hold")) {
          var mine = gate;
          holding.incrementAndGet();
          mine.await();
          holding.decrementAndGet();
        } else {
          int ms = Integer.parseInt(target.replaceAll(".*[?&]ms=(\\d+).*", "$1"));
          var id = target.replaceAll(".*[?&]id=([^&]*).*", "$1");
          long start = System.currentTimeMillis();
          boolean left = !quiet(s, in, ms);
          calls.put(id, new Call(start, System.currentTimeMillis(), left));
          if (left) return;
        }
        var body = "ok";
        s.getOutputStream()
            .write(
                ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body)
                    .getBytes());
      }
    } catch (IOException | InterruptedException _) {
      // the caller is gone
    }
  }

  /** True if the caller was still there after ms. */
  private static boolean quiet(Socket s, InputStream in, int ms) throws IOException {
    s.setSoTimeout(ms);
    try {
      return in.read() >= 0;
    } catch (SocketTimeoutException e) {
      s.setSoTimeout(0);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /** The request line, after reading the headers too; null at the end of the connection. */
  private static String head(InputStream in) throws IOException {
    String first = null;
    var line = new StringBuilder();
    for (int b; (b = in.read()) >= 0; ) {
      if (b == '\r') continue;
      if (b != '\n') {
        line.append((char) b);
        continue;
      }
      if (line.isEmpty()) return first;
      if (first == null) first = line.toString();
      line.setLength(0);
    }
    return null;
  }

  /** Answers everybody who is held. */
  void release() {
    var old = gate;
    gate = new CountDownLatch(1);
    old.countDown();
  }

  @Override
  public void close() throws IOException {
    server.close();
    release();
  }
}
