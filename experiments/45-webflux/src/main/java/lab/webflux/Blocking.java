package lab.webflux;

/** One blocking line in a service with a single event loop thread. */
class Blocking {
  static void run(Upstream upstream) throws Exception {
    Main.title("one blocking line, one event loop thread; /ping is sent 0.4 s after the request");
    int port = upstream.port();
    System.out.println("expected: a blocked loop answers /ping after 1500 - 400 = 1100 ms");
    Main.together(
        () -> one("P2", port, "reactive", false, "/string/sleep"),
        () -> one("P2", port, "reactive", true, "/string/sleep"),
        () -> one("P2", port, "reactive", true, "/mono/sleep"),
        () -> one("P2", port, "reactive", true, "/mono/block"),
        () -> one("P3", port, "reactive", true, "/mono/jdbc"),
        () -> one("P3", port, "servlet", true, "/mono/jdbc"),
        () -> one("P4", port, "reactive", false, "/mono/jdbc/elastic"),
        () -> one("P4", port, "reactive", true, "/mono/jdbc/elastic"));
  }

  static String one(String p, int upstream, String type, boolean virtual, String path)
      throws Exception {
    try (var app =
        Proc.app(
            upstream,
            "-Dreactor.netty.ioWorkerCount=1",
            Main.TYPE + type,
            Main.VIRTUAL + virtual)) {
      int before = app.log.size();
      var answer = new Proc.Reply[1];
      var slow =
          Thread.startVirtualThread(() -> {
            try {
              answer[0] = app.get(path);
            } catch (Exception e) {
              answer[0] = new Proc.Reply(0, e.toString(), 0);
            }
          });
      Thread.sleep(400);
      long ping = app.get("/ping").ms();
      slow.join();
      var log = app.log.subList(before, app.log.size());
      var text =
          "%s %-8s virtual=%-5s %-19s /ping %4d ms; status %d after %4d ms, warnings and errors in the log: %d"
              .formatted(
                  p,
                  type,
                  virtual,
                  path,
                  ping,
                  answer[0].status(),
                  answer[0].ms(),
                  log.stream().filter(l -> l.matches(".* (WARN|ERROR) .*")).count());
      if (answer[0].status() == 200) return text + "\n   ran on " + answer[0].body();
      return text
          + "\n   "
          + log.stream()
              .filter(l -> l.contains("Exception: "))
              .findFirst()
              .orElse(answer[0].body());
    }
  }
}
