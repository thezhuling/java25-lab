package lab.nativeimage;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Scanner;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/// Runs in a container of its own that shares the network of the service, so nothing passes through
/// the port forwarding of Docker. Each line it reads is `requests connections windows`: it waits
/// for the port, sends one request, then the rest of the first requests one after the other, then
/// loads the service over many connections and counts per window of five seconds. One request is a
/// POST or the GET of what the POST stored.
public class Load {
  static final int PORT = 18025, WINDOW_MS = 5000;

  public static void main(String[] args) throws Exception {
    System.out.println("LOADER");
    for (var in = new Scanner(System.in); in.hasNextInt(); ) {
      try {
        measure(in.nextInt(), in.nextInt(), in.nextInt());
      } catch (Exception e) {
        System.out.println("ERROR " + e);
      }
    }
  }

  static void measure(int requests, int connections, int windows) throws Exception {
    long open = awaitPort();
    long start = System.nanoTime(), first;
    try (var c = new Connection()) {
      c.pair();
      first = c.firstNanos - start;
      for (int i = 2; i < requests; i += 2) c.pair();
    }
    System.out.printf("FIRST %d %.3f %.3f%n", open, first / 1e6, (System.nanoTime() - start) / 1e6);
    if (windows == 0) return;
    var done = new AtomicLong();
    long end = System.nanoTime() + windows * WINDOW_MS * 1_000_000L;
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < connections; i++)
        threads.submit(() -> {
          try (var c = new Connection()) {
            while (System.nanoTime() < end) {
              c.pair();
              done.addAndGet(2);
            }
          } catch (Exception e) {
            System.out.println("ERROR " + e);
          }
        });
      long before = 0;
      for (int w = 0; w < windows; w++) {
        Thread.sleep(WINDOW_MS);
        long now = done.get();
        System.out.println("WINDOW " + (now - before) * 1000 / WINDOW_MS);
        before = now;
      }
    }
    System.out.println("DONE");
  }

  /** Nanoseconds since 1970 when the port accepted a connection. */
  static long awaitPort() throws Exception {
    for (long end = System.nanoTime() + 60_000_000_000L; System.nanoTime() < end; ) {
      try (var socket = new Socket("127.0.0.1", PORT)) {
        var now = Instant.now();
        return now.getEpochSecond() * 1_000_000_000L + now.getNano();
      } catch (IOException e) {
        Thread.sleep(1);
      }
    }
    throw new IOException("the port did not open within a minute");
  }

  static class Connection implements AutoCloseable {
    private static final String JSON =
        "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-07-01\",\"adults\":1}";
    private static final byte[] POST =
        ("POST /quotes HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: "
                + JSON.length()
                + "\r\n\r\n"
                + JSON)
            .getBytes(StandardCharsets.UTF_8);
    private final Socket socket = new Socket("127.0.0.1", PORT);
    private final BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 65536);
    long firstNanos;

    Connection() throws IOException {
      socket.setTcpNoDelay(true);
      socket.setSoTimeout(30_000);
    }

    /** A POST and a GET. A quote without the six offers is not a success. */
    void pair() throws IOException {
      var body = ask(POST);
      if (firstNanos == 0) firstNanos = System.nanoTime();
      if (body.split("\"flightNo\"", -1).length != 8) throw new IOException("offers: " + body);
      var id = body.substring(body.indexOf(':') + 1, body.indexOf(','));
      ask(("GET /quotes/" + id + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private String ask(byte[] request) throws IOException {
      socket.getOutputStream().write(request);
      var status = line();
      if (!status.startsWith("HTTP/1.1 200")) throw new IOException("got " + status);
      int length = -1;
      for (String header; !(header = line()).isEmpty(); )
        if (header.toLowerCase().startsWith("content-length:"))
          length = Integer.parseInt(header.substring(15).strip());
      if (length >= 0) return new String(in.readNBytes(length), StandardCharsets.UTF_8);
      var body = new StringBuilder();
      while (true) {
        int size = Integer.parseInt(line(), 16);
        body.append(new String(in.readNBytes(size), StandardCharsets.ISO_8859_1));
        line();
        if (size == 0) return body.toString();
      }
    }

    private String line() throws IOException {
      var line = new StringBuilder();
      for (int c; (c = in.read()) != '\n'; ) {
        if (c < 0) throw new IOException("connection closed");
        if (c != '\r') line.append((char) c);
      }
      return line.toString();
    }

    @Override
    public void close() throws IOException {
      socket.close();
    }
  }
}
