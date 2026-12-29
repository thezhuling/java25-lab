package lab.headers;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/** Every connection sends its next request as soon as it has the answer. */
class Load {
  private static final Pattern LENGTH = Pattern.compile("(?i)content-length: (\\d+)");
  private static final AtomicInteger next = new AtomicInteger();

  record Result(long requests, double perSecond) {}

  /** A path that ends in / gets a number from 0 to keys - 1. */
  static Result run(int port, String path, int keys, int connections, int ms) throws Exception {
    var requests = new AtomicLong();
    var failed = new AtomicLong();
    long start = System.nanoTime(), end = start + ms * 1_000_000L;
    var threads = new Thread[connections];
    for (int i = 0; i < connections; i++)
      threads[i] =
          Thread.ofPlatform()
              .start(() -> {
                try (var s = new Socket("127.0.0.1", port)) {
                  s.setTcpNoDelay(true);
                  s.setSoTimeout(30_000);
                  var buffer = new byte[4096];
                  while (System.nanoTime() < end) {
                    int key = Math.floorMod(next.getAndIncrement(), keys);
                    request(s, path.endsWith("/") ? path + key : path, buffer);
                    requests.incrementAndGet();
                  }
                } catch (IOException e) {
                  failed.incrementAndGet();
                }
              });
    for (var t : threads) t.join();
    if (failed.get() > 0) throw new IllegalStateException(failed + " connections failed: " + path);
    return new Result(requests.get(), requests.get() * 1e9 / (System.nanoTime() - start));
  }

  static void once(int port, String path) throws IOException {
    try (var s = new Socket("127.0.0.1", port)) {
      request(s, path, new byte[4096]);
    }
  }

  private static void request(Socket s, String path, byte[] buffer) throws IOException {
    s.getOutputStream()
        .write(
            ("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
    var in = s.getInputStream();
    int n = 0;
    while (true) {
      int r = in.read(buffer, n, buffer.length - n);
      if (r < 0) throw new IOException("closed by the server");
      n += r;
      var text = new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
      if (!text.contains("\r\n\r\n")) continue;
      if (!text.startsWith("HTTP/1.1 200")) throw new IOException(text);
      var m = LENGTH.matcher(text);
      // without a length the body is chunked and ends with an empty chunk
      if (m.find()
          ? n >= text.indexOf("\r\n\r\n") + 4 + Integer.parseInt(m.group(1))
          : text.endsWith("0\r\n\r\n")) return;
    }
  }
}
