package lab.http3;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient.Version;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import lab.http3.exercise.Http3Caller;
import lab.http3.exercise.Http3Caller.Answer;
import lab.http3.exercise.Http3Caller.Strategy;

/// `bin/lesson 48-http3 check`: checks `Http3Caller`, about 30 seconds.
class ExerciseCheck {
  private static final Duration LIMIT = Duration.ofSeconds(2);
  private static final Duration RETRY_AFTER = Duration.ofSeconds(3);
  private static final List<Strategy> MAY_FALL_BACK =
      List.of(Strategy.REQUEST, Strategy.CLIENT, Strategy.ALT_SVC);

  /// What a call may take on top of the limit before the check calls it too slow.
  private static final long SLACK = 300;

  private int failed;

  private record Seen(Answer answer, Exception error, long millis) {
    boolean ok() {
      return answer != null && answer.status() == 200;
    }

    @Override
    public String toString() {
      return (error == null ? "" + answer : "" + error) + " after " + millis + " ms";
    }
  }

  static boolean run(UdpGate switched) throws Exception {
    var check = new ExerciseCheck();
    System.out.println("-- UDP works");
    for (var s : Strategy.values()) check.open(s);
    System.out.println("-- UDP is swallowed");
    for (var s : MAY_FALL_BACK) check.blocked(s);
    check.onlyHttp3();
    System.out.println("-- the limit, and sending twice");
    check.silentServer();
    check.slowServer();
    System.out.println("-- UDP comes back");
    check.comesBack(switched);
    System.out.println(
        check.failed == 0 ? "EXERCISE PASSED" : "NOT YET: " + check.failed + " FAIL");
    return check.failed == 0;
  }

  private void check(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println(ok ? "PASS " + what : "FAIL " + what + ", but: " + seen);
  }

  private static Http3Caller caller() {
    return new Http3Caller(Calls.tls(), LIMIT, RETRY_AFTER);
  }

  private static Seen call(Http3Caller caller, int port, String path, Strategy s) {
    long start = System.nanoTime();
    try {
      var answer = caller.call(URI.create("https://localhost:" + port + path), s);
      return new Seen(answer, null, Calls.millis(start));
    } catch (Exception e) {
      return new Seen(null, e, Calls.millis(start));
    }
  }

  private void open(Strategy s) {
    try (var caller = caller()) {
      call(caller, Inside.PASS, "/", s);
      call(caller, Inside.PASS, "/", s);
      var third = call(caller, Inside.PASS, "/", s);
      check(
          third.ok() && third.answer().version() == Version.HTTP_3 && !third.answer().fellBack(),
          s + ": the third call uses HTTP/3 and did not fall back",
          third);
    }
  }

  private void blocked(Strategy s) {
    try (var caller = caller()) {
      var first = call(caller, Inside.DROP, "/", s);
      var second = call(caller, Inside.DROP, "/", s);
      var third = call(caller, Inside.DROP, "/", s);
      long max = LIMIT.toMillis() + SLACK;
      check(first.ok() && first.millis() <= max, s + ": the first call answers in time", first);
      check(second.ok() && second.millis() <= max, s + ": so does the second", second);
      check(
          third.ok() && third.millis() <= 200 && third.answer().fellBack(),
          s + ": the third knows about the failure and does not wait",
          third);
    }
  }

  private void onlyHttp3() {
    try (var caller = caller()) {
      // Another strategy fails first: what it leaves behind must not send H3_ONLY over TCP.
      for (int i = 0; i < 2; i++) call(caller, Inside.DROP, "/", Strategy.REQUEST);
      var seen = call(caller, Inside.DROP, "/", Strategy.H3_ONLY);
      check(
          seen.error() instanceof java.io.IOException && seen.millis() <= LIMIT.toMillis() + SLACK,
          "H3_ONLY: fails in time and never uses TCP",
          seen);
    }
  }

  /// Nobody finishes a handshake here, over UDP or TCP, so every attempt of its own may use up its
  /// own timeout.
  private void silentServer() throws Exception {
    try (var _ = new ServerSocket(Inside.SILENT, 50, InetAddress.getLoopbackAddress());
        var caller = caller()) {
      var seen = call(caller, Inside.SILENT, "/", Strategy.REQUEST);
      check(
          seen.error() instanceof java.io.IOException && seen.millis() <= LIMIT.toMillis() + SLACK,
          "a server that never answers a handshake: all attempts together stay within the limit",
          seen);
    }
  }

  private void slowServer() throws Exception {
    var requests = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", Inside.SLOW), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          try {
            Thread.sleep(5000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          exchange.close();
        });
    server.start();
    try (var caller = caller()) {
      call(caller, Inside.PASS, "/", Strategy.REQUEST); // the connection exists already
      var seen = call(caller, Inside.PASS, "/slow", Strategy.REQUEST);
      Thread.sleep(300);
      check(
          requests.get() == 1 && seen.error() != null && seen.millis() <= LIMIT.toMillis() + SLACK,
          "a slow server: the call fails in time, and the server got the request once",
          requests + " requests, " + seen);
      var next = call(caller, Inside.PASS, "/", Strategy.REQUEST);
      check(
          next.ok() && next.answer().version() == Version.HTTP_3,
          "a slow answer is no reason to give up HTTP/3",
          next);
    } finally {
      server.stop(0);
    }
  }

  private void comesBack(UdpGate gate) throws Exception {
    try (var caller = caller()) {
      for (int i = 0; i < 3; i++) call(caller, Inside.SWITCHED, "/", Strategy.REQUEST);
      gate.open();
      Thread.sleep(RETRY_AFTER.plusMillis(500));
      call(caller, Inside.SWITCHED, "/", Strategy.REQUEST);
      var seen = call(caller, Inside.SWITCHED, "/", Strategy.REQUEST);
      check(
          seen.ok() && seen.answer().version() == Version.HTTP_3 && !seen.answer().fellBack(),
          "the same caller uses HTTP/3 again after retryAfter",
          seen);
    }
  }
}
