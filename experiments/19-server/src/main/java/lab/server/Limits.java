package lab.server;

import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Connections, threads and queues: fill each of them and look from both sides. Counts, not timings.
 */
class Limits {
  static final int HOLD_MS = 2000, CONNECT_MS = 900;

  static void run() throws Exception {
    ServerLab.section(
        "3 threads.max=10, max-connections=20, accept-count=10; clients come one by one, each"
            + " request takes "
            + HOLD_MS
            + " ms");
    System.out.println(
        "in theory: 10 run, 10 wait inside Tomcat, 10 wait in the kernel, the rest gets no"
            + " connection");
    crowd("P7 platform threads", 60, 5, 10, ServerLab.PLATFORM);
    crowd("P7 virtual threads ", 60, 5, 10, ServerLab.VIRTUAL);
    crowd("P7 virtual threads, accept-count=1000", 250, 2, 1000, ServerLab.VIRTUAL);
    crowd(
        "P7 virtual threads, accept-count=1000, all clients at the same moment",
        250,
        0,
        1000,
        ServerLab.VIRTUAL);
    idle();
  }

  static Proc server(int accept, String... more) throws Exception {
    var args =
        new ArrayList<>(
            List.of(
                "app",
                "--server.tomcat.threads.max=10",
                "--server.tomcat.max-connections=20",
                "--server.tomcat.accept-count=" + accept));
    args.addAll(List.of(more));
    return new Proc(List.of("-Xmx256m"), args.toArray(String[]::new));
  }

  static void crowd(String name, int clients, int apartMs, int accept, String threads)
      throws Exception {
    try (var server = server(accept, threads)) {
      Load.port = Integer.parseInt(server.hello.get("port"));
      try (var s = Load.connect(1000)) {
        Load.request(s, "/work?ms=0&kb=0");
      }
      Thread.sleep(200);
      AtomicInteger connected = new AtomicInteger(),
          timeout = new AtomicInteger(),
          refused = new AtomicInteger();
      var answered = new ConcurrentLinkedQueue<Long>();
      var broken = new ConcurrentLinkedQueue<String>();
      var all = new ArrayList<Thread>();
      long start = System.nanoTime();
      for (int i = 0; i < clients; i++) {
        all.add(
            Thread.ofVirtual()
                .start(() -> {
                  Socket s;
                  try {
                    s = Load.connect(CONNECT_MS);
                  } catch (SocketTimeoutException e) {
                    timeout.incrementAndGet();
                    return;
                  } catch (ConnectException e) {
                    refused.incrementAndGet();
                    return;
                  } catch (Exception e) {
                    refused.incrementAndGet();
                    return;
                  } // reset while connecting
                  connected.incrementAndGet();
                  try (s) {
                    int status = Load.request(s, "/work?kb=0&ms=" + HOLD_MS);
                    if (status == 200) answered.add((System.nanoTime() - start) / 1_000_000);
                    else broken.add("status " + status);
                  } catch (Exception e) {
                    broken.add(e.toString());
                  }
                }));
        if (apartMs > 0) Thread.sleep(apartMs);
      }
      Thread.sleep(
          CONNECT_MS + 200); // everybody is connected or has given up, and no request is done yet
      var a = server.ask("count");
      int running = Integer.parseInt(a.get("inFlight")),
          accepted = Integer.parseInt(a.get("connections")),
          queued = Integer.parseInt(a.get("queued"));
      int reset = broken.size();
      System.out.printf(
          "%s, %d clients: Tomcat accepted %d (%d running, %d in the queue of the thread pool), %d"
              + " more think they are connected but are only in the kernel, connect timeout %d,"
              + " refused %d, connected and then reset %d%n",
          name,
          clients,
          accepted,
          running,
          queued,
          connected.get() - reset - accepted,
          timeout.get(),
          refused.get(),
          reset);
      if (clients > 100) return; // the number in the kernel is all we want to know here
      for (var t : all) t.join();
      var waves = new TreeMap<Long, Integer>();
      answered.forEach(ms -> waves.merge(ms / HOLD_MS * HOLD_MS / 1000, 1, Integer::sum));
      System.out.printf("%s   answers after {seconds=how many}: %s%n", name, waves);
    }
  }

  /** 20 connections that have their answers and just stay open. */
  static void idle() throws Exception {
    try (var server = server(10, ServerLab.VIRTUAL, "--server.tomcat.keep-alive-timeout=3s")) {
      Load.port = Integer.parseInt(server.hello.get("port"));
      var sleepers = new ArrayList<Socket>();
      for (int i = 0; i < 20; i++) {
        var s = Load.connect(1000);
        Load.request(s, "/work?ms=0&kb=0");
        sleepers.add(s);
      }
      long t = System.nanoTime();
      try (var s = Load.connect(1000)) {
        long connected = (System.nanoTime() - t) / 1_000_000;
        Load.send(s, "/work?ms=0&kb=0");
        Thread.sleep(500);
        var a = server.ask("count");
        int status = Load.answer(s.getInputStream());
        System.out.printf(
            "P8 20 idle keep-alive connections, keep-alive-timeout=3s: running requests %s,"
                + " accepted connections %s; a new client connects in %d ms, but gets its answer"
                + " (%d) after %d ms%n",
            a.get("inFlight"),
            a.get("connections"),
            connected,
            status,
            (System.nanoTime() - t) / 1_000_000);
      }
      for (var s : sleepers) Load.close(s);
    }
  }
}
