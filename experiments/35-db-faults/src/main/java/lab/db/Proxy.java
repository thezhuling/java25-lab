package lab.db;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A TCP proxy in front of MySQL. It can go silent without closing anything, or cut at COMMIT. */
public class Proxy implements AutoCloseable {
  public enum Commit {
    PASS,
    CUT_BEFORE, // MySQL never gets it
    CUT_AFTER // MySQL gets it, its answer is lost
  }

  private final ServerSocket server = new ServerSocket(0, 200, InetAddress.getLoopbackAddress());
  private final int target;
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();
  public volatile boolean silent;
  volatile Commit commit = Commit.PASS;

  public Proxy(int target) throws IOException {
    this.target = target;
    Thread.startVirtualThread(() -> {
      try {
        while (true) serve(server.accept());
      } catch (IOException e) {
        // closed
      }
    });
  }

  public int port() {
    return server.getLocalPort();
  }

  private void serve(Socket client) {
    Thread.startVirtualThread(() -> {
      open.add(client);
      while (silent) sleep(20); // a new connection gets no answer either
      try {
        var mysql = new Socket(InetAddress.getLoopbackAddress(), target);
        client.setTcpNoDelay(true);
        mysql.setTcpNoDelay(true);
        open.add(mysql);
        Thread.startVirtualThread(() -> pump(client, mysql, true));
        Thread.startVirtualThread(() -> pump(mysql, client, false));
      } catch (IOException e) {
        close(client);
      }
    });
  }

  private void pump(Socket from, Socket to, boolean request) {
    var buffer = new byte[16384];
    try {
      for (int n; (n = from.getInputStream().read(buffer)) > 0; ) {
        while (silent) sleep(20);
        boolean cut =
            request
                && commit != Commit.PASS
                && new String(buffer, 0, n, StandardCharsets.ISO_8859_1)
                    .toUpperCase()
                    .contains("COMMIT");
        if (cut && commit == Commit.CUT_BEFORE) break;
        if (cut) open.remove(to); // from here on the answer goes nowhere
        if (!request && !open.contains(from)) break;
        to.getOutputStream().write(buffer, 0, n);
        if (cut) {
          sleep(300);
          break;
        }
      }
    } catch (IOException e) {
      // the other side is gone
    }
    while (silent) sleep(20); // nobody hears about it
    close(from);
    close(to);
  }

  /** The network is back: what was open is dead, new connections work. */
  public void heal() {
    for (var s : open) close(s);
    silent = false;
  }

  private void close(Socket s) {
    open.remove(s);
    try {
      s.close();
    } catch (IOException e) {
      // already closed
    }
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() throws IOException {
    server.close();
    for (var s : open) close(s);
  }
}
