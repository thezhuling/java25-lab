package lab.shutdown;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Stands between modern and MySQL, closing it is a database that is down. */
class Forward implements AutoCloseable {
  final ServerSocket listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();

  Forward(int target) throws IOException {
    Thread.ofVirtual()
        .start(() -> {
          try {
            while (true) {
              var in = listener.accept();
              var out = new Socket("127.0.0.1", target);
              open.add(in);
              open.add(out);
              copy(in, out);
              copy(out, in);
            }
          } catch (IOException e) {
            /* closed */
          }
        });
  }

  private static void copy(Socket from, Socket to) {
    Thread.ofVirtual()
        .start(() -> {
          try (from;
              to) {
            from.getInputStream().transferTo(to.getOutputStream());
          } catch (IOException e) {
            /* closed */
          }
        });
  }

  @Override
  public void close() throws IOException {
    listener.close();
    for (var s : open) s.close();
  }
}
