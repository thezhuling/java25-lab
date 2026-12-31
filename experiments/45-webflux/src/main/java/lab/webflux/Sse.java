package lab.webflux;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An event stream client on a plain socket, so that it decides when to read and when to leave. It
 * keeps every line with the time since the request.
 */
class Sse implements AutoCloseable {
  record Line(long ms, String text) {}

  final List<Line> lines = new CopyOnWriteArrayList<>();
  final long start = System.nanoTime();
  volatile boolean ended;
  private final Socket socket;
  private final Thread reader;

  Sse(int port, String path, boolean read) throws IOException {
    socket = new Socket(InetAddress.getLoopbackAddress(), port);
    socket
        .getOutputStream()
        .write(
            ("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n")
                .getBytes());
    reader = read ? Thread.startVirtualThread(this::read) : null;
  }

  private void read() {
    try {
      var in = new BufferedInputStream(socket.getInputStream());
      var status = line(in);
      if (!status.contains(" 200")) add(status);
      while (!line(in).isEmpty()) {} // headers
      var rest = new ByteArrayOutputStream();
      while (true) {
        int size = Integer.parseInt(line(in), 16); // the stream is chunked
        if (size == 0) break;
        for (byte b : in.readNBytes(size))
          if (b == '\n') {
            if (rest.size() > 0) add(rest.toString());
            rest.reset();
          } else rest.write(b);
        line(in);
      }
    } catch (IOException | NumberFormatException _) {
      // closed, by one side or the other
    }
    ended = true;
  }

  private void add(String text) {
    lines.add(new Line((System.nanoTime() - start) / 1_000_000, text));
  }

  private static String line(InputStream in) throws IOException {
    var line = new StringBuilder();
    for (int b; (b = in.read()) != '\n'; ) {
      if (b < 0) throw new IOException("end of stream");
      if (b != '\r') line.append((char) b);
    }
    return line.toString();
  }

  /** Waits for the server to end the stream. */
  boolean end(long timeoutMs) throws InterruptedException {
    return reader.join(java.time.Duration.ofMillis(timeoutMs)) && ended;
  }

  /** Leaves. The time in ms since 1970. */
  long leave() throws IOException {
    long now = System.currentTimeMillis();
    socket.close();
    return now;
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }
}
