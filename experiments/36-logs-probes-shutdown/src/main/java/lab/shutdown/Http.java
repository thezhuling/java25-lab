package lab.shutdown;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** Plain sockets: unlike the JDK client they never repeat a request behind our back. */
class Http {
  /** Status 0 means there was no answer, text then says why. */
  record Answer(int status, String text) {
    @Override
    public String toString() {
      return status == 0 ? text : "" + status;
    }
  }

  static Answer get(int port, String path) {
    return send(port, "GET", path, "", "");
  }

  /** On a new connection, closed afterwards. */
  static Answer send(int port, String method, String path, String headers, String body) {
    try (var s = connect(port)) {
      return ask(s, method, path, headers + "Connection: close\r\n", body);
    } catch (ConnectException e) {
      return new Answer(0, "connection refused");
    } catch (IOException e) {
      return new Answer(0, "connection closed without an answer");
    }
  }

  static Socket connect(int port) throws IOException {
    var s = new Socket();
    s.setSoLinger(true, 0); // no TIME_WAIT, there are thousands of these
    s.setTcpNoDelay(true);
    s.setSoTimeout(60_000);
    s.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
    return s;
  }

  static Answer ask(Socket s, String method, String path, String headers, String body)
      throws IOException {
    s.getOutputStream()
        .write(
            (method
                    + " "
                    + path
                    + " HTTP/1.1\r\nHost: lab\r\nContent-Length: "
                    + body.length()
                    + "\r\n"
                    + headers
                    + "\r\n"
                    + body)
                .getBytes(StandardCharsets.UTF_8));
    var in = s.getInputStream();
    if (headers.contains("Connection: close")) return parse(in.readAllBytes());
    var first = new byte[4096];
    int n = in.read(first); // small answers only
    return parse(java.util.Arrays.copyOf(first, Math.max(0, n)));
  }

  private static Answer parse(byte[] all) throws IOException {
    var text = new String(all, StandardCharsets.UTF_8);
    if (text.length() < 12) throw new IOException("no answer");
    int end = text.indexOf("\r\n\r\n");
    return new Answer(
        Integer.parseInt(text.substring(9, 12)), end < 0 ? "" : text.substring(end + 4));
  }
}
