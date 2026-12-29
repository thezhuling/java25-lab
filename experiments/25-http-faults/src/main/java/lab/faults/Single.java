package lab.faults;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

/**
 * One search at a time: how often a request is sent, and how long one call can take. No load, so
 * these run side by side.
 */
class Single {
  static void run() throws Exception {
    System.out.println("\n-- P5 P6 P9 one search at a time");
    System.out.println(
        "theory: 503 after 1.9 s, retry after 0.2 to 0.3 s, then no answer for 2 s = 4.1 to 4.2 s;"
            + " unreachable 1 + 0.2 to 0.3 + 1 = 2.2 to 2.3 s; the longest possible 2 + 0.3 + 2 ="
            + " 4.3 s");
    try (var executor = Executors.newCachedThreadPool()) {
      var parts = new ArrayList<Callable<String>>();
      parts.add(() -> budget("group timeout 10 s ", "--lab.group-timeout=10000"));
      parts.add(() -> budget("group timeout 3.5 s"));
      parts.add(() -> resend("the settings of the exercise", "jdk", List.of()));
      parts.add(() ->
          resend(
              "-Djdk.httpclient.enableAllMethodRetry=true",
              "jdk",
              List.of("-Djdk.httpclient.enableAllMethodRetry=true")));
      parts.add(() ->
          resend(
              "the application also retries every I/O error",
              "jdk",
              List.of(),
              "--lab.retry-io=true"));
      parts.add(() -> resend("Apache client", "http-components", List.of()));
      for (var f : executor.invokeAll(parts)) System.out.println(f.get());
    }
  }

  static String budget(String title, String... args) throws Exception {
    var s = new Supplier[] {new Supplier(), new Supplier(), new Supplier()};
    try (var nobody = new Supplier.Unreachable();
        var service =
            Proc.service(
                    List.of(),
                    HttpFaults.url(s[0].port()),
                    HttpFaults.url(nobody.socket.getLocalPort()),
                    HttpFaults.url(s[2].port()),
                    "jdk",
                    args)
                .ready()) {
      for (int i = 0; i < 3; i++) service.get("/search");
      var out =
          new StringBuilder(
              "P9 "
                  + title
                  + "  alpha: 503 after 1.9 s, then stuck; beta: unreachable; gamma: stuck");
      for (int i = 0; i < 2; i++) {
        s[0].lateErrors.set(1);
        s[2].latency = Supplier.STUCK;
        long t = System.nanoTime();
        var body = service.get("/search").body();
        out.append("\n      search ")
            .append((System.nanoTime() - t) / 1_000_000)
            .append(" ms   ")
            .append(body.replace("\n", "   "));
        for (var x : s) x.heal();
      }
      return out.toString();
    } finally {
      for (var x : s) x.close();
    }
  }

  static String resend(String title, String client, List<String> jvm, String... args)
      throws Exception {
    var s = new Supplier[] {new Supplier(), new Supplier(), new Supplier()};
    try (var service = HttpFaults.start(s, client, jvm, args).ready()) {
      for (int i = 0; i < 20; i++) service.get("/search");
      var out =
          new StringBuilder("P5 P6 " + title + ", requests sent: alpha GET, beta GET, gamma POST");
      for (var x : s) x.closeOpen();
      Supplier.sleep(300);
      out.append(one(service, s, "peer closed idle connections 300 ms ago"));
      for (var x : s) x.closeOpen();
      Supplier.sleep(2200); // Apache looks at a connection again only when it was idle for 2 s
      for (var x : s) x.net = Supplier.Net.CLOSES_ON_REQUEST;
      out.append(one(service, s, "peer closes on the request, new connection"));
      for (var x : s) x.heal();
      service.get("/search");
      for (var x : s) x.net = Supplier.Net.CLOSES_ON_REQUEST;
      out.append(one(service, s, "peer closes on the request, reused connection"));
      for (var x : s) x.heal();
      service.get("/search");
      for (var x : s) x.resetOpen();
      out.append(one(service, s, "peer resets the only idle connection"));
      s[0].status = 503;
      s[1].status = 429;
      s[2].status = 503;
      out.append(one(service, s, "alpha 503, beta 429, gamma 503"));
      return out.toString();
    } finally {
      for (var x : s) x.close();
    }
  }

  static String one(Proc service, Supplier[] s, String what) throws Exception {
    for (var x : s) x.requests.set(0);
    var body = service.get("/search").body();
    return "\n      %-46s %d %d %d   %s"
        .formatted(
            what,
            s[0].requests.get(),
            s[1].requests.get(),
            s[2].requests.get(),
            body.replace("\n", "   "));
  }
}
