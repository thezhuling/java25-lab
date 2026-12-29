package lab.server;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.regex.Pattern;

/**
 * The load generator, a JVM of its own. Every connection sends its next request as soon as it has
 * the answer, so the concurrency is the number of connections. Plain sockets keep the client cheap.
 */
class Load {
  static final AtomicInteger errors = new AtomicInteger(),
      noConnection = new AtomicInteger(); // since the last open
  static final AtomicIntegerArray histogram =
      new AtomicIntegerArray(20_000); // answers per latency in ms
  static volatile String firstError = "none";
  static volatile int generation; // connections of an older one end
  static int port, open;

  static void run(String[] args) throws Exception {
    port = Integer.parseInt(args[0]);
    System.out.println("R files=" + App.files());
    for (String line; (line = IO.readln()) != null; ) {
      var word = line.split(" ");
      switch (word[0]) {
        case "downstream" -> System.out.println("R port=" + downstream());
        case "open" -> {
          open(Integer.parseInt(word[1]), word[2]);
          System.out.println("R open=" + open);
        }
        case "stop" -> {
          generation++;
          open = 0;
          Thread.sleep(300);
          System.out.println("R open=0");
        }
        case "window" -> window(Integer.parseInt(word[1]));
        default -> Runtime.getRuntime().halt(0);
      }
    }
  }

  /**
   * About 4000 connects per second: a connect is done before the server accepts it, and more would
   * overflow the accept queue.
   */
  static void open(int target, String path) throws Exception {
    errors.set(0);
    noConnection.set(0);
    int more = target - open;
    var pace = new Semaphore(16);
    var connected = new CountDownLatch(more);
    var go = new CountDownLatch(1);
    int mine = generation;
    for (int i = 0; i < more; i++) {
      int delay = i * ServerLab.WAIT_MS / more;
      Thread.ofVirtual()
          .start(() -> {
            Socket s = null;
            for (boolean first = true; generation == mine; first = false) {
              try {
                if (s == null) {
                  pace.acquireUninterruptibly();
                  try {
                    s = connect(10_000);
                    Thread.sleep(4);
                  } finally {
                    pace.release();
                  }
                }
                if (first) {
                  connected.countDown();
                  go.await();
                  Thread.sleep(delay);
                } // or all of them would come in waves
                while (generation == mine) {
                  long t = System.nanoTime();
                  int status = request(s, path);
                  if (status != 200) throw new IOException("status " + status);
                  histogram.incrementAndGet(
                      (int) Math.min(histogram.length() - 1, (System.nanoTime() - t) / 1_000_000));
                }
                close(s);
              } catch (Exception e) {
                if ((s == null ? noConnection : errors).getAndIncrement() == 0)
                  firstError = e.toString().replace(' ', '_');
                if (first && s == null) connected.countDown();
                close(s);
                s = null;
                try {
                  Thread.sleep(100);
                } catch (InterruptedException x) {
                  return;
                }
              }
            }
          });
    }
    connected.await();
    go.countDown();
    open = target;
  }

  static void window(int ms) throws Exception {
    for (int i = 0; i < histogram.length(); i++) histogram.set(i, 0);
    long cpu = cpu(), t = System.nanoTime();
    Thread.sleep(ms);
    double seconds = (System.nanoTime() - t) / 1e9;
    long usedCpu = cpu() - cpu;
    var counts = new int[histogram.length()];
    long all = 0;
    for (int i = 0; i < counts.length; i++) all += counts[i] = histogram.get(i);
    System.out.println(
        "R rps="
            + Math.round(all / seconds)
            + " p50="
            + at(counts, all, 0.5)
            + " p99="
            + at(counts, all, 0.99)
            + " errors="
            + errors
            + " noConnection="
            + noConnection
            + " cpu="
            + Math.round(usedCpu / seconds / 1e7)
            + " first="
            + firstError);
  }

  static int at(int[] counts, long all, double q) {
    long seen = 0;
    for (int i = 0; i < counts.length; i++)
      if ((seen += counts[i]) > 0 && seen >= all * q) return i;
    return -1;
  }

  static long cpu() {
    return ((com.sun.management.OperatingSystemMXBean)
            java.lang.management.ManagementFactory.getOperatingSystemMXBean())
        .getProcessCpuTime();
  }

  static Socket connect(int timeout) throws IOException {
    var s = new Socket();
    s.setSoLinger(true, 0); // reset on close: no TIME_WAIT, macOS only has 16384 ephemeral ports
    s.setTcpNoDelay(true);
    s.connect(new InetSocketAddress("127.0.0.1", port), timeout);
    s.setSoTimeout(15_000);
    return s;
  }

  static void close(Socket s) {
    try {
      if (s != null) s.close();
    } catch (IOException e) {
      /* gone anyway */
    }
  }

  static int request(Socket s, String path) throws IOException {
    send(s, path);
    return answer(s.getInputStream());
  }

  static void send(Socket s, String path) throws IOException {
    s.getOutputStream()
        .write(
            ("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
  }

  static final Pattern LENGTH = Pattern.compile("(?i)content-length: (\\d+)");

  static int answer(InputStream in) throws IOException {
    var buffer = new byte[1024];
    int n = 0, end = -1, total = Integer.MAX_VALUE, status = 0;
    while (n < total) {
      if (n == buffer.length)
        return status == 0
            ? -1
            : status; // only error pages are that long, the caller closes the connection
      int r = in.read(buffer, n, buffer.length - n);
      if (r < 0) throw new IOException("closed by the server");
      n += r;
      if (end < 0) {
        var text = new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
        if ((end = text.indexOf("\r\n\r\n")) < 0) continue;
        status = Integer.parseInt(text.substring(9, 12));
        var m = LENGTH.matcher(text);
        if (status != 200 || !m.find()) return status == 200 ? -1 : status;
        total = end + 4 + Integer.parseInt(m.group(1));
      }
    }
    return status;
  }

  /** A slow service for /call: waits as long as the query says. */
  static int downstream() throws IOException {
    var listener = new ServerSocket(0, 4096, java.net.InetAddress.getByName("127.0.0.1"));
    Thread.ofVirtual()
        .start(() -> {
          try {
            while (true) {
              var s = listener.accept();
              s.setSoLinger(true, 0);
              s.setTcpNoDelay(true);
              Thread.ofVirtual()
                  .start(() -> {
                    try (s) {
                      var in = s.getInputStream();
                      var buffer = new byte[2048];
                      for (int n = 0, r; (r = in.read(buffer, n, buffer.length - n)) > 0; ) {
                        n += r;
                        var text = new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
                        if (!text.endsWith("\r\n\r\n")) continue;
                        n = 0;
                        Thread.sleep(
                            Integer.parseInt(
                                text.substring(text.indexOf("ms=") + 3, text.indexOf(" HTTP"))));
                        s.getOutputStream()
                            .write(
                                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\nok"
                                    .getBytes(StandardCharsets.ISO_8859_1));
                      }
                    } catch (Exception e) {
                      /* the server under test is gone */
                    }
                  });
            }
          } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        });
    return listener.getLocalPort();
  }
}
