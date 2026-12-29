package lab.migrate;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A server on a bare socket: keeps every request exactly as it arrived. One request per connection.
 * The last part of the path decides the answer: /status/404, /slow/1500, /stream, /endless;
 * everything else is 200.
 */
class Recorder implements AutoCloseable {
  static final class Request {
    final byte[] raw, body;
    final String line; // bytes as Latin-1 characters
    final List<String[]> headers = new ArrayList<>();

    Request(byte[] raw, String head, byte[] body) {
      this.raw = raw;
      this.body = body;
      String[] lines = head.split("\r\n");
      line = lines[0];
      for (int i = 1; i < lines.length; i++) headers.add(lines[i].split(": ?", 2));
    }

    String method() {
      return line.substring(0, line.indexOf(' '));
    }

    /** Between the first and the last space: a client may send a space inside the target. */
    String target() {
      return line.substring(line.indexOf(' ') + 1, line.lastIndexOf(' '));
    }

    List<String> all(String name) {
      List<String> values = new ArrayList<>();
      for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) values.add(h[1]);
      return values;
    }
  }

  final List<Request> requests = new CopyOnWriteArrayList<>();

  /** How many /endless answers are still being written. */
  volatile int writing;

  private final ServerSocket server;
  private final ExecutorService threads =
      Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r);
        t.setDaemon(true);
        return t;
      });

  Recorder() throws IOException {
    server = new ServerSocket(0, 200, InetAddress.getByName("127.0.0.1"));
    threads.execute(() -> {
      while (!server.isClosed()) {
        try {
          Socket s = server.accept();
          threads.execute(() -> serve(s));
        } catch (IOException e) {
          return;
        }
      }
    });
  }

  int port() {
    return server.getLocalPort();
  }

  String url() {
    return "http://127.0.0.1:" + port();
  }

  static int freePort() throws IOException {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  private void serve(Socket socket) {
    try (Socket s = socket) {
      s.setTcpNoDelay(true);
      Request r = read(new BufferedInputStream(s.getInputStream()));
      requests.add(r);
      answer(r.target().split("\\?")[0].split("/"), s.getOutputStream());
    } catch (IOException | InterruptedException e) {
      /* the client has gone */
    }
  }

  private void answer(String[] path, OutputStream out) throws IOException, InterruptedException {
    String last = path.length == 0 ? "" : path[path.length - 1],
        before = path.length < 2 ? "" : path[path.length - 2];
    if (last.equals("stream") || last.equals("endless")) {
      out.write(
          ascii(
              "HTTP/1.1 200 OK\r\n"
                  + "Content-Type: text/plain\r\n"
                  + "Transfer-Encoding: chunked\r\n"
                  + "Connection: close\r\n\r\n"));
      boolean endless = last.equals("endless");
      if (endless)
        synchronized (this) {
          writing++;
        }
      try {
        for (int i = 0; endless ? i < 400 : i < 5; i++) {
          out.write(ascii("a\r\npart " + i % 10 + "    \r\n"));
          out.flush();
          Thread.sleep(endless ? 20 : 100);
        }
        out.write(ascii("0\r\n\r\n"));
      } finally {
        if (endless)
          synchronized (this) {
            writing--;
          }
      }
      return;
    }
    int status = before.equals("status") ? Integer.parseInt(last) : 200;
    if (before.equals("slow")) Thread.sleep(Integer.parseInt(last));
    String body = status == 200 ? "{\"id\":7}" : "{\"error\":\"no\"}";
    out.write(
        ascii(
            "HTTP/1.1 "
                + status
                + " X\r\nContent-Type: application/json\r\nContent-Length: "
                + body.length()
                + "\r\nConnection: close\r\n\r\n"
                + body));
  }

  private static Request read(InputStream in) throws IOException {
    ByteArrayOutputStream raw = new ByteArrayOutputStream(), body = new ByteArrayOutputStream();
    String head = "";
    while (!head.endsWith("\r\n\r\n")) head += (char) one(in, raw);
    Request r = new Request(null, head, null);
    if (!r.all("Transfer-Encoding").isEmpty()) {
      for (; ; ) {
        String size = "";
        while (!size.endsWith("\r\n")) size += (char) one(in, raw);
        int n = Integer.parseInt(size.trim(), 16);
        for (int i = 0; i < n; i++) body.write(one(in, raw));
        one(in, raw);
        one(in, raw);
        if (n == 0) break;
      }
    } else if (!r.all("Content-Length").isEmpty()) {
      for (int i = Integer.parseInt(r.all("Content-Length").get(0)); i > 0; i--)
        body.write(one(in, raw));
    }
    return new Request(raw.toByteArray(), head, body.toByteArray());
  }

  private static int one(InputStream in, ByteArrayOutputStream copy) throws IOException {
    int b = in.read();
    if (b < 0) throw new EOFException();
    copy.write(b);
    return b;
  }

  private static byte[] ascii(String s) {
    return s.getBytes(StandardCharsets.ISO_8859_1);
  }

  @Override
  public void close() throws IOException {
    server.close();
    threads.shutdownNow();
  }
}
