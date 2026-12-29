package lab.shutdown;

import java.util.ArrayList;
import java.util.List;
import org.h2.tools.Server;

/** What the two probes say while a service starts, loses its database and stops. */
class Probes {
  static final String LIVE = "/actuator/health/liveness",
      READY = "/actuator/health/readiness",
      HEALTH = "/actuator/health";

  static void run() throws Exception {
    System.out.println("== 2b. Probes ==");
    var h2 = Server.createTcpServer("-tcpPort", "0", "-ifNotExists").start();
    var database =
        List.of(
            "--spring.datasource.url=jdbc:h2:tcp://127.0.0.1:" + h2.getPort() + "/mem:lab",
            "--spring.datasource.hikari.connection-timeout=1000",
            "--management.endpoint.health.show-components=always");
    var stricter = new ArrayList<>(database);
    stricter.add("--management.endpoint.health.group.readiness.include=readinessState,db");
    int management = Child.freePort();
    try (var starting = Child.app(Child.freePort(), "--lab.startup-ms=1500");
        var plain = Child.app(Child.freePort(), database.toArray(String[]::new));
        var strict = Child.app(Child.freePort(), stricter.toArray(String[]::new));
        var stopping =
            Child.app(
                Child.freePort(),
                "--management.server.port=" + management,
                "--management.server.address=127.0.0.1",
                "--management.endpoint.health.probes.add-additional-paths=true")) {
      starting(starting);
      plain.ready();
      strict.ready();
      stopping.ready(management);
      row("P8 database up", plain, strict);
      h2.stop();
      row("P8 database down", plain, strict);
      stopping(stopping, management);
    } finally {
      h2.stop();
    }
    System.out.println();
  }

  /** Prints every change until the service is ready. */
  static void starting(Child c) throws Exception {
    long t = System.nanoTime();
    var last = "";
    while (!last.endsWith("readiness 200")) {
      if (System.nanoTime() - t > 60e9) throw new IllegalStateException(c.tail());
      var now =
          "business request %s, liveness %s, readiness %s"
              .formatted(
                  Http.get(c.port, "/work?ms=0"), Http.get(c.port, LIVE), Http.get(c.port, READY));
      if (!now.equals(last))
        System.out.printf(
            "P8 starting, startup task of 1.5 s, +%4d ms: %s%n",
            (System.nanoTime() - t) / 1_000_000, now);
      last = now;
      Thread.sleep(20);
    }
  }

  static void row(String what, Child plain, Child strict) {
    System.out.printf(
        "%s: health %s, liveness %s, readiness %s; with readiness.include=readinessState,db:"
            + " liveness %s, readiness %s%n",
        what,
        Http.get(plain.port, HEALTH),
        Http.get(plain.port, LIVE),
        Http.get(plain.port, READY),
        Http.get(strict.port, LIVE),
        Http.get(strict.port, READY));
  }

  /** A request of 1.5 s is running and a connection is idle when the SIGTERM comes. */
  static void stopping(Child c, int management) throws Exception {
    System.out.println(
        "P7 before the stop: readiness on the main port "
            + Http.get(c.port, "/readyz")
            + ", on the management port "
            + Http.get(management, READY));
    try (var idle = Http.connect(c.port)) {
      Http.ask(idle, "GET", "/readyz", "", "");
      var answer = new java.util.concurrent.CompletableFuture<Http.Answer>();
      Thread.ofVirtual().start(() -> answer.complete(Http.get(c.port, "/work?ms=1500")));
      Thread.sleep(300);
      long t = System.nanoTime();
      int from = c.out.size();
      var exit = new java.util.concurrent.CompletableFuture<Long>();
      Thread.ofVirtual()
          .start(() -> {
            try {
              exit.complete(c.stop());
            } catch (InterruptedException e) {
              exit.completeExceptionally(e);
            }
          });
      Thread.sleep(500);
      String kept;
      try {
        kept = Http.ask(idle, "GET", "/readyz", "", "").toString();
      } catch (java.io.IOException e) {
        kept = "connection closed without an answer";
      }
      var onManagement = Http.get(management, READY);
      System.out.println(
          "P7 0.5 s into the stop: readiness on a new connection "
              + Http.get(c.port, "/readyz")
              + "; on a connection that was idle "
              + kept
              + "; on the management port "
              + onManagement
              + " "
              + (onManagement.text().contains("OUT_OF_SERVICE") ? "OUT_OF_SERVICE" : ""));
      System.out.println(
          "P7 the running request got "
              + answer.get()
              + ", the JVM ended after "
              + exit.get()
              + " ms");
      for (var line : c.out.subList(from, c.out.size())) {
        var text = line.text();
        if (text.startsWith("T ")) print(t, line.at(), text.substring(2));
        else if (text.contains("raceful shutdown") || text.contains("Pausing"))
          print(t, line.at(), "log: " + text.substring(text.indexOf(" : ") + 3));
      }
    }
  }

  static void print(long from, long at, String what) {
    System.out.printf("P7    +%4d ms  %s%n", (at - from) / 1_000_000, what);
  }
}
