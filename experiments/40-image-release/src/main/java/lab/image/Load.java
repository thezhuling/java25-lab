package lab.image;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/// One connection, one request after the other: a POST, then a GET of what it stored. It needs
/// nothing but the JDK, so it also runs inside an image that has no curl:
///
/// ```
/// java -cp application.jar lab.image.Load HOST PORT REQUESTS
/// java -cp application.jar lab.image.Load                     reads such lines from stdin
/// ```
public class Load {
  record Result(double firstMs, double allMs) {}

  public static void main(String[] args) throws Exception {
    if (args.length == 3) {
      one(args);
      return;
    }
    System.out.println("LOADER");
    for (var line : (Iterable<String>) new java.util.Scanner(System.in).tokens()::iterator)
      one(line.split(":"));
  }

  private static void one(String[] args) throws Exception {
    var r = awaitAndRun(args[0], Integer.parseInt(args[1]), Integer.parseInt(args[2]));
    System.out.println("LOAD " + r.firstMs() + " " + r.allMs());
  }

  /** Tries for a minute to get a connection, then runs. */
  static Result awaitAndRun(String host, int port, int requests) throws Exception {
    for (int i = 0; ; i++) {
      try (var probe = new Socket(host, port)) {
        break;
      } catch (IOException e) {
        if (i == 600) throw e;
        Thread.sleep(100);
      }
    }
    return run(host, port, requests);
  }

  static Result run(String host, int port, int requests) throws IOException {
    try (var socket = new Socket(host, port)) {
      socket.setTcpNoDelay(true);
      socket.setSoTimeout(30_000);
      var in = new BufferedInputStream(socket.getInputStream(), 1 << 16);
      var out = socket.getOutputStream();
      var json = "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-07-01\",\"adults\":1}";
      var post =
          ("POST /quotes HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: "
                  + json.length()
                  + "\r\n\r\n"
                  + json)
              .getBytes(StandardCharsets.UTF_8);
      long start = System.nanoTime(), first = 0;
      String id = null;
      for (int i = 0; i < requests; i++) {
        out.write(
            i % 2 == 0
                ? post
                : ("GET /quotes/" + id + " HTTP/1.1\r\nHost: x\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
        var body = answer(in);
        if (i % 2 == 0) id = body.substring(body.indexOf(':') + 1, body.indexOf(','));
        if (i == 0) first = System.nanoTime() - start;
      }
      return new Result(first / 1e6, (System.nanoTime() - start) / 1e6);
    }
  }

  private static String answer(BufferedInputStream in) throws IOException {
    var status = line(in);
    if (!status.startsWith("HTTP/1.1 200")) throw new IOException("got " + status);
    int length = -1;
    for (String header; !(header = line(in)).isEmpty(); )
      if (header.toLowerCase().startsWith("content-length:"))
        length = Integer.parseInt(header.substring(15).strip());
    if (length >= 0) return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    var body = new StringBuilder(); // chunked
    while (true) {
      int size = Integer.parseInt(line(in), 16);
      body.append(new String(in.readNBytes(size), StandardCharsets.ISO_8859_1));
      line(in);
      if (size == 0) return body.toString();
    }
  }

  private static String line(BufferedInputStream in) throws IOException {
    var line = new StringBuilder();
    for (int c; (c = in.read()) != '\n'; ) {
      if (c < 0) throw new IOException("connection closed");
      if (c != '\r') line.append((char) c);
    }
    return line.toString();
  }
}
