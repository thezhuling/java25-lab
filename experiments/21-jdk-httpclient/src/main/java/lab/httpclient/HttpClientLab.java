package lab.httpclient;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * What does an HTTP client do with its connections, and what changes when httpclient5 appears on
 * the classpath? Measure with bin/lock bin/lesson 21-jdk-httpclient. LAB_SMALL=1 only checks that
 * the program works. LAB_PART=1 is reuse and HTTP/2, 2 is httpclient5, 3 is the optional part,
 * default 123. LAB_CHECK=modern/target/modern.jar checks the exercise.
 */
public class HttpClientLab {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
  static final String VIRTUAL = "--spring.threads.virtual.enabled=true";
  static final String HTTP1 = "HTTP_1_1", HTTP2 = "HTTP_2";
  static Path store;

  public static void main(String[] args) throws Exception {
    if (System.getenv("LAB_CHECK") != null) {
      ModernCheck.run(Path.of(System.getenv("LAB_CHECK")));
      return;
    }
    long t0 = System.nanoTime();
    if (SMALL) System.out.println("LAB_SMALL: functional check, the timings mean nothing");
    load();
    var part = System.getenv().getOrDefault("LAB_PART", "123");
    var dir = Files.createTempDirectory("lab-tls");
    store = dir.resolve("server.p12");
    try {
      certificate();
      if (part.contains("1")) {
        reuse();
        streams();
        multiplex();
      }
      if (part.contains("2")) apache();
      if (part.contains("3")) optional();
    } finally {
      Files.deleteIfExists(store);
      Files.delete(dir);
    }
    load();
    System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
  }

  // --- 1a, what the pool of the JDK client does and does not do

  static void reuse() throws Exception {
    section("1a connection reuse, JDK HttpClient, HTTP/1.1 over TLS");
    try (var server = tls(100)) {
      int n = SMALL ? 50 : 200, rounds = SMALL ? 2 : 5;
      try (var shared = raw(server, HTTP1);
          var fresh = raw(server, HTTP1)) {
        shared.ask("shared " + n);
        fresh.ask("new " + n);
        server.ask("take");
        var a = new ArrayList<Double>();
        var b = new ArrayList<Double>();
        for (int r = 0; r < rounds; r++)
          for (var c : r % 2 == 0 ? List.of(shared, fresh) : List.of(fresh, shared)) {
            double ms = c.num((c == shared ? "shared " : "new ") + n, "us") / 1000.0;
            (c == shared ? a : b).add(ms);
            if (r < 2)
              System.out.printf(
                  "P1 round %d, %d requests one after the other, %s: %.0f ms, connections used"
                      + " %s%n",
                  r + 1,
                  n,
                  c == shared ? "one client    " : "a new one each",
                  ms,
                  server.ask("take").get("used"));
            else server.ask("take");
          }
        compare("P1 a new client each / one client", b, a, "ms");
      }

      System.out.println();
      for (var option : List.of("", "-Djdk.httpclient.connectionPoolSize=10"))
        try (var client = raw(server, HTTP1, option)) {
          for (int batch = 1; batch <= 2; batch++) {
            var answer = client.ask("burst 100 300");
            Thread.sleep(200);
            var seen = server.ask("take");
            System.out.printf(
                "P2 %-42s batch %d, 100 at once: %s ok, at the server %s at a time, on %s"
                    + " connections, %s of them new%n",
                name(option),
                batch,
                answer.get("ok"),
                seen.get("peak"),
                seen.get("used"),
                seen.get("opened"));
          }
        }
      System.out.println();
      for (var option : List.of("", "-Djdk.httpclient.keepalive.timeout=1"))
        try (var client = raw(server, HTTP1, option)) {
          client.ask("shared 1");
          server.ask("take");
          Thread.sleep(2500);
          client.ask("shared 1");
          System.out.printf(
              "P3 %-42s a request after 2.5 s without any: %s new connection(s)%n",
              name(option), server.ask("take").get("opened"));
        }
    }
  }

  // --- 1b, who limits the streams on one HTTP/2 connection

  static void streams() throws Exception {
    section(
        "1b HTTP/2 over TLS: many requests at once, each waits 300 ms. The server says how many"
            + " streams it accepts");
    for (int allowed : new int[] {100, 200})
      try (var server = tls(allowed)) {
        for (var option :
            allowed == 100 ? List.of("", "-Djdk.httpclient.maxstreams=500") : List.of(""))
          try (var client = raw(server, HTTP2, option)) {
            if (option.isEmpty() && allowed == 100) {
              client.ask("burst 100 300");
              var cold = server.ask("take");
              client.ask("burst 100 300");
              var warm = server.ask("take");
              System.out.printf(
                  "P4 a new client, 100 at once: %s connections; the next 100: %s connection(s), %s"
                      + " new%n",
                  cold.get("used"), warm.get("used"), warm.get("opened"));
            } else {
              client.ask("shared 1");
            }
            server.ask("take");
            var answer = client.ask("burst 150 300");
            var seen = server.ask("take");
            System.out.printf(
                "P5 server accepts %d, client %-35s 150 at once on an open connection: %s ok, %s"
                    + " failed, first error %s, %s connection(s), %s new%n",
                allowed,
                name(option),
                answer.get("ok"),
                answer.get("failed"),
                answer.get("error"),
                seen.get("used"),
                seen.get("opened"));
          }
      }
  }

  // --- 1c, 100 connections against one

  static void multiplex() throws Exception {
    section("1c HTTP/1.1 against HTTP/2, same server, both over TLS, 100 threads");
    int threads = 100, rounds = SMALL ? 2 : 7, calls = 10, many = SMALL ? 20 : 200;
    System.out.printf(
        "in theory %d calls of 50 ms one after the other = %d ms for both, if all %d threads run at"
            + " once%n",
        calls, calls * 50, threads);
    try (var server = tls(1000);
        var one = raw(server, HTTP1);
        var two = raw(server, HTTP2)) {
      for (var c : List.of(one, two)) {
        c.ask("shared 1");
        for (int i = 0; i < (SMALL ? 1 : 5); i++) c.ask("load " + threads + " " + many + " 0");
      }
      server.ask("take");
      for (var test : List.of("P4 50 " + calls, "P6 0 " + many)) {
        var w = test.split(" ");
        int wait = Integer.parseInt(w[1]), n = Integer.parseInt(w[2]);
        var a = new ArrayList<Double>();
        var b = new ArrayList<Double>();
        for (int r = 0; r < rounds; r++)
          for (var c : r % 2 == 0 ? List.of(one, two) : List.of(two, one)) {
            var answer = c.ask("load " + threads + " " + n + " " + wait);
            if (!answer.get("failed").equals("0"))
              System.out.println(w[0] + " FAILED REQUESTS " + answer);
            double ms = Long.parseLong(answer.get("us")) / 1000.0;
            (c == one ? a : b).add(wait == 0 ? threads * n / ms * 1000 : ms);
            var seen = server.ask("take");
            if (r == 0)
              System.out.printf(
                  "%s wait %2d ms, %-8s %s connections, at the server up to %s at a time%n",
                  w[0], wait, c == one ? HTTP1 : HTTP2, seen.get("used"), seen.get("peak"));
          }
        compare(
            w[0] + " wait " + wait + " ms, HTTP/2 / HTTP/1.1",
            b,
            a,
            wait == 0 ? "requests/s" : "ms");
      }
    }
  }

  // --- 2, the same application with and without httpclient5

  record Variant(
      String name,
      String prediction,
      boolean apache,
      int atOnce,
      List<String> jvm,
      String... args) {}

  static void apache() throws Exception {
    int threads = 200, calls = SMALL ? 1 : 10, wait = 50, rounds = SMALL ? 1 : 3;
    section(
        "2 RestClient.Builder of Boot: "
            + threads
            + " virtual threads, "
            + calls
            + " calls each, every call waits "
            + wait
            + " ms");
    var variants =
        List.of(
            new Variant("no httpclient5", "P7", false, threads, List.of()),
            new Variant("httpclient5 added", "P7", true, 5, List.of()),
            new Variant("httpclient5, per route 200", "P8", true, 25, List.of("-Dlab.route=200")),
            new Variant(
                "httpclient5, per route 200, total 200",
                "P8",
                true,
                threads,
                List.of("-Dlab.route=200", "-Dlab.total=200")),
            new Variant(
                "httpclient5, but factory=jdk",
                "P8",
                true,
                threads,
                List.of(),
                "--spring.http.clients.imperative.factory=jdk"));
    for (var v : variants)
      System.out.printf(
          "in theory %-38s %d calls / %3d at a time x %d ms = %d ms%n",
          v.name, threads * calls, v.atOnce, wait, threads * calls / v.atOnce * wait);
    var clients = new LinkedHashMap<Variant, Proc>();
    var times = new LinkedHashMap<Variant, List<Double>>();
    // -1: Tomcat would close a connection after 100 requests
    try (var server =
        new Proc(
            false,
            List.of("-Xmx512m"),
            Server.class,
            "--server.port=0",
            VIRTUAL,
            "--server.tomcat.max-keep-alive-requests=-1")) {
      for (var v : variants) {
        var jvm = new ArrayList<>(v.jvm);
        jvm.addAll(List.of("-Xmx512m", "-Dlab.port=" + server.hello.get("port")));
        var args = new ArrayList<>(List.of(v.args));
        args.add(VIRTUAL);
        var client = new Proc(v.apache, jvm, BootClient.class, args.toArray(String[]::new));
        clients.put(v, client);
        times.put(v, new ArrayList<>());
        var hints =
            List.copyOf(client.log).stream()
                .filter(l ->
                    l.toLowerCase()
                        .matches(
                            ".*(httpclient5|httpcomponents|clienthttprequestfactory|apache).*"))
                .toList();
        System.out.printf(
            "%s %-38s uses %s, lines in the start log about it: %d%n",
            v.prediction, v.name, client.hello.get("factory"), hints.size());
        for (int i = 0; i < (SMALL ? 1 : 10); i++) client.ask("50 20 0");
      }
      for (int r = 0; r < rounds; r++)
        for (var v : r % 2 == 0 ? variants : variants.reversed()) {
          var client = clients.get(v);
          // while the others were measured, the server has closed the idle connections; open them
          // again
          client.ask("100 1 5");
          client.ask("200 1 5");
          server.ask("take");
          var answer = client.ask(threads + " " + calls + " " + wait);
          var seen = server.ask("take");
          double ms = Long.parseLong(answer.get("us")) / 1000.0;
          times.get(v).add(ms);
          System.out.printf(
              "%s round %d %-38s %6.0f ms, failed %s, at the server up to %3s at a time on %3s"
                  + " connections, %s ms each; one call as the caller sees it: median %d ms,"
                  + " slowest %d ms; with an Upgrade header %s of %s%n",
              v.prediction,
              r + 1,
              v.name,
              ms,
              answer.get("failed"),
              seen.get("peak"),
              seen.get("used"),
              seen.get("ms"),
              Long.parseLong(answer.get("p50")) / 1000,
              Long.parseLong(answer.get("max")) / 1000,
              seen.get("upgrades"),
              seen.get("requests"));
        }
    } finally {
      for (var c : clients.values()) c.close();
    }
    System.out.println();
    var base = times.get(variants.getFirst());
    for (var v : variants.subList(1, variants.size()))
      compare(v.prediction + " " + v.name + " / no httpclient5", times.get(v), base, "ms");
  }

  // --- 3

  static void optional() throws Exception {
    section("3 optional: closing the JDK client, and a limit for the body");
    try (var server = tls(100);
        var client = raw(server, HTTP1)) {
      var close = client.ask("close");
      System.out.printf(
          "P9 close() 100 ms after a request of 500 ms was sent: returned after %s ms, the answer"
              + " was \"%s\"; a request afterwards: %s%n",
          close.get("ms"), close.get("pending"), close.get("after"));
      for (var path : List.of("/wait?ms=0", "/big?mb=64")) {
        var unread = client.ask("unread " + path);
        System.out.printf(
            "P9 shutdown() while an InputStream body is neither read nor closed, %s: terminated"
                + " within 1 s: %s; after closing the stream: %s%n",
            path.startsWith("/wait") ? "2 bytes" : "64 MB  ",
            unread.get("unread"),
            unread.get("closed"));
      }
      var leak = client.ask("leak");
      System.out.printf(
          "P9 50 clients, one request each: %s selector threads more; after close(): %s%n",
          leak.get("open"), leak.get("closed"));
      server.ask("take");
      var limit = client.ask("limit");
      Thread.sleep(300);
      System.out.printf(
          "P9 limiting(ofByteArray(), 1 MB), the server wants to send 64 MB: %s%n",
          limit.get("whole"));
      System.out.printf(
          "P9 limiting(ofInputStream(), 1 MB): status %s arrives, then after %s bytes: %s%n",
          limit.get("status"), limit.get("read"), limit.get("stream"));
      System.out.printf(
          "P9 the server wrote %d KB for both together, of %d KB%n",
          server.num("take", "sentKb"), 2 * 64 * 1024);
    }
  }

  // --- helpers

  static Proc tls(int streams) throws Exception {
    return new Proc(
        false,
        List.of("-Xmx512m", "-Dlab.streams=" + streams),
        Server.class,
        "--server.port=0",
        VIRTUAL,
        "--server.http2.enabled=true",
        "--server.tomcat.max-keep-alive-requests=-1",
        "--server.ssl.key-store=" + store,
        "--server.ssl.key-store-password=changeit");
  }

  static Proc raw(Proc server, String version, String... options) throws Exception {
    var jvm = new ArrayList<>(List.of("-Xmx512m"));
    for (var o : options) if (!o.isEmpty()) jvm.add(o);
    return new Proc(
        false,
        jvm,
        Raw.class,
        "https://127.0.0.1:" + server.hello.get("port"),
        store.toString(),
        HttpClient.Version.valueOf(version).name());
  }

  static String name(String option) {
    return option.isEmpty() ? "default" : option.substring(2);
  }

  static void certificate() throws Exception {
    var keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/keytool").toString(),
                "-genkeypair",
                "-alias",
                "lab",
                "-keyalg",
                "EC",
                "-dname",
                "CN=localhost",
                "-ext",
                "san=ip:127.0.0.1",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-storepass",
                "changeit",
                "-keystore",
                store.toString())
            .redirectErrorStream(true)
            .start();
    var out = new String(keytool.getInputStream().readAllBytes());
    if (keytool.waitFor() != 0) throw new IllegalStateException(out);
  }

  static double median(List<Double> v) {
    var s = v.stream().sorted().toList();
    return (s.get((s.size() - 1) / 2) + s.get(s.size() / 2)) / 2;
  }

  static String show(List<Double> v) {
    return "%.0f (%.0f .. %.0f)".formatted(median(v), Collections.min(v), Collections.max(v));
  }

  static void compare(String what, List<Double> a, List<Double> b, String unit) {
    boolean overlap =
        Collections.min(a) <= Collections.max(b) && Collections.min(b) <= Collections.max(a);
    System.out.printf(
        "%s: %s %s against %s, %s%n",
        what,
        show(a),
        unit,
        show(b),
        overlap ? "ranges overlap, no difference" : "%.2f times".formatted(median(a) / median(b)));
    System.out.printf("      every round: %s | %s%n", rounded(a), rounded(b));
  }

  static List<Long> rounded(List<Double> v) {
    return v.stream().map(Math::round).toList();
  }

  static void load() throws Exception {
    var p = new ProcessBuilder("uptime").redirectErrorStream(true).start();
    System.out.println(
        "machine: "
            + Runtime.getRuntime().availableProcessors()
            + " cores, JDK "
            + Runtime.version()
            + ", "
            + new String(p.getInputStream().readAllBytes())
                .strip()
                .replaceAll(".*(load average)", "$1"));
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
