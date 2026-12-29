package lab.migrate;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * One recorder and one child JVM per client, the same command to each, then the recorded requests
 * side by side.
 */
class Contract {
  /** Reported apart, they are not part of the contract. */
  static final Set<String> TRANSPORT =
      Set.of(
          "host",
          "user-agent",
          "connection",
          "upgrade",
          "http2-settings",
          "accept-encoding",
          "content-length",
          "transfer-encoding");

  record Client(String name, Recorder peer, Proc proc, Map<String, Set<String>> transport) {
    /** The request as text, or what the caller got when nothing was sent. */
    String request(String id) {
      peer.requests.clear();
      var answer = proc.ask(id);
      if (peer.requests.isEmpty()) return "no request: " + answer;
      var all = new ArrayList<String>();
      for (var r : peer.requests) {
        if (!id.startsWith("apache"))
          for (var h : r.headers)
            if (TRANSPORT.contains(h[0].toLowerCase())
                && !List.of("host", "content-length", "transfer-encoding")
                    .contains(h[0].toLowerCase()))
              transport.computeIfAbsent(h[0].toLowerCase(), k -> new TreeSet<>()).add(h[1]);
        if (r.body.length > 0)
          transport
              .computeIfAbsent("body framing", k -> new TreeSet<>())
              .add(r.all("Transfer-Encoding").isEmpty() ? "Content-Length" : "chunked for " + id);
        all.add(text(r));
      }
      return String.join("  AND  ", all)
          + (answer.startsWith("throws") ? "   caller " + answer : "");
    }

    String outcome(String id) {
      return proc.ask(id);
    }
  }

  static String text(Recorder.Request r) {
    var s = new StringBuilder(r.method() + " " + ascii(r.target()));
    var names = new LinkedHashSet<String>(List.of("content-type", "accept"));
    r.headers.stream()
        .map(h -> h[0].toLowerCase())
        .filter(h -> !TRANSPORT.contains(h))
        .sorted()
        .forEach(names::add);
    for (var name : names)
      for (var value : r.all(name)) s.append(" | ").append(name).append(": ").append(ascii(value));
    if (r.body.length > 0)
      s.append(" | body ")
          .append(
              r.body.length > 200 || !r.all("content-encoding").isEmpty()
                  ? r.body.length
                      + " bytes"
                      + (r.body[0] == 0x1f ? ", gzip" : r.body[0] == '{' ? ", plain" : "")
                  : new String(
                      r.body,
                      r.target().contains("gamma")
                          ? Charset.forName("GB18030")
                          : StandardCharsets.UTF_8));
    return s.toString();
  }

  /** Bytes that must not appear in a request line are made visible. */
  static String ascii(String latin1) {
    var s = new StringBuilder();
    for (char c : latin1.toCharArray())
      s.append(c > 126 ? "\\x%02X".formatted((int) c) : String.valueOf(c));
    return s.toString();
  }

  static void run(Path baseline) throws Exception {
    try (var ra = new Recorder();
        var rh = new Recorder();
        var rb = new Recorder();
        var rc = new Recorder()) {
      var dead = "http://127.0.0.1:" + Recorder.freePort() + "/";
      var a =
          new Client(
              "A",
              ra,
              start(
                  Main.java11(),
                  Main.classpath("feign-2021", List.of()),
                  "lab.migrate.FeignMain",
                  ra,
                  dead,
                  "feign."),
              new LinkedHashMap<>());
      var b =
          new Client(
              "B",
              rb,
              start(
                  Main.java(),
                  Main.classpath("feign-2026", List.of()),
                  "lab.migrate.FeignMain",
                  rb,
                  dead,
                  "spring.cloud.openfeign."),
              new LinkedHashMap<>());
      var c =
          new Client(
              "C",
              rc,
              start(
                  Main.java(),
                  Main.TARGET.resolve("classes")
                      + java.io.File.pathSeparator
                      + Main.TARGET.resolve("lib")
                      + "/*",
                  "lab.migrate.HttpServiceMain",
                  rc,
                  dead,
                  ""),
              new LinkedHashMap<>());
      if (!baseline.toString().isEmpty()) {
        record(a, baseline);
        System.exit(0);
      }
      // the same as A, but feign-httpclient sends; only the lines that differ are printed
      var h =
          new Client(
              "A'",
              rh,
              start(
                  Main.java11(),
                  Main.classpath("feign-2021", List.of()),
                  "lab.migrate.FeignMain",
                  rh,
                  dead,
                  "feign.",
                  "-Dfeign.apache=true"),
              new LinkedHashMap<>());
      var all = new Client[] {a, b, c, h};

      System.out.println(
          "\n-- 1a what is sent. A to B is the upgrade, B to C is the change of client");
      requests(all, "P1", "search", "two @RequestParam, no produces", true);
      requests(all, "P1", "json", "JSON string, consumes and produces", false);
      requests(all, "P1", "list", "@RequestParam List", false);
      requests(all, "P1", "map", "@RequestParam Map with a null and a list", false);
      requests(all, "P1", "value", "value with space, plus, &, =, /, %2F, Chinese", false);
      requests(all, "P1", "produces", "two values in produces", false);
      requests(all, "P1", "empty-post", "POST without a body", false);
      requests(all, "P1", "alpha", "legacy alpha", false);
      requests(all, "P1", "beta", "legacy beta", false);
      requests(all, "P1", "gamma", "legacy gamma, byte[]", false);
      requests(all, "P2", "uri-append", "URI /base and a path in the annotation", true);
      requests(all, "P2", "uri-encoded", "URI with %20, %2F and Chinese already encoded", false);
      requests(all, "P2", "uri-plus", "URI with a plain + in the query", false);
      requests(all, "P2", "uri-keys", "URI with repeated and empty keys", false);
      requests(all, "P2", "uri-slash", "URI that ends in /", false);
      requests(all, "P2", "uri-param", "URI with a query and @RequestParam", true);
      requests(all, "P3", "uri-call", "URI, @RequestHeader Map and body", true);
      requests(all, "P3", "both-types", "Content-Type in the annotation and in the Map", true);
      requests(all, "P3", "fixed-headers", "headers= with a list, a colon, a bare charset", true);
      requests(all, "P3", "typed", "headers= with only a Content-Type", false);
      requests(all, "P3", "json-header", "@RequestHeader with {\"a\":1}", false);
      requests(all, "P3", "braces-header", "@RequestHeader with {token}", false);
      requests(all, "P4", "bare", "parameter without annotation", true);
      requests(all, "P4", "text", "Chinese String as text/plain", true);
      requests(all, "P4", "xml", "Chinese String as application/xml", true);
      requests(all, "P4", "untyped", "Chinese String without a content type", false);
      requests(all, "P4", "form", "form content type and @RequestParam", true);
      requests(all, "P4", "item", "object as JSON", false);
      requests(all, "P4", "get-consumes", "GET with consumes", false);
      requests(all, "P4", "get-body", "GET with a body", false);
      requests(all, "P4", "null-param", "null @RequestParam", true);
      requests(all, "P4", "null-header", "null @RequestHeader", true);
      requests(all, "P4", "null-body", "null @RequestBody", false);
      requests(all, "P6", "signed", "RequestInterceptor, ClientHttpRequestInterceptor", false);
      requests(all, "P6", "compressed", "request compression, body of 5011 bytes", true);

      System.out.println("\n-- 1b what the caller gets");
      outcomes(all, "P5", "404", "404 as feign.Response, ResponseEntity", "404+");
      outcomes(all, "P5", "500", "500 as feign.Response, ResponseEntity", "500+");
      outcomes(all, "P5", "404-entity", "404 as ResponseEntity everywhere", null);
      outcomes(all, "P5", "404-typed", "404 as String", null);
      line(
          "P5",
          "404 as an object, in the group that does not throw",
          "C+",
          c.outcome("404-object+"));
      outcomes(
          all, "P5", "stream", "stream: Response, ResponseEntity<InputStream>", "stream-plain+");
      line("P5", "the same as ResponseEntity<byte[]>", "C", c.outcome("stream-bytes"));
      for (var id : List.of("endless-open", "endless-close"))
        for (var client : List.of(a, b, c)) {
          int before = client.peer.writing;
          var answer = client.outcome(id);
          Thread.sleep(400);
          line(
              "P5",
              id.equals("endless-open") ? "stream left open" : "stream closed early",
              client.name,
              answer
                  + (client.peer.writing > before
                      ? ", 400 ms later the server is still sending"
                      : ", the server noticed"));
        }
      outcomes(all, "P6", "decoder", "ErrorDecoder, defaultStatusHandler", null);
      outcomes(all, "P6", "client", "who sends", null);
      for (var client : List.of(a, b))
        line(
            "P6",
            "who sends, with feign-httpclient switched on",
            client.name,
            client.outcome("client-apache")
                + "; GET with a body: "
                + client.request("apache-get-body"));
      outcomes(all, "P6", "timeouts", "timeouts when nothing is set", null);
      for (var client : List.of(a, b))
        line(
            "P6",
            "feign.client.config.* says 300 ms",
            client.name,
            client.outcome("timeouts-old-key"));
      for (var client : List.of(a, b))
        line(
            "P6",
            "spring.cloud.openfeign.client.config.* says 300 ms",
            client.name,
            client.outcome("timeouts-new-key"));
      for (var client : List.of(a, b))
        line(
            "P6",
            "feign.circuitbreaker.enabled=true, 500",
            client.name,
            client.outcome("breaker-old-key"));
      for (var client : List.of(a, b)) {
        line("P7", "fallbackFactory, 500", client.name, client.outcome("fallback-500"));
        line(
            "P7",
            "fallbackFactory, connection refused",
            client.name,
            client.outcome("fallback-dead"));
        line(
            "P7",
            "fallbackFactory, read timeout 300 ms",
            client.name,
            client.outcome("fallback-late"));
        line(
            "P7",
            "fallbackFactory, 1.5 s, read timeout 5 s",
            client.name,
            client.outcome("fallback-slow"));
        line("P7", "fallbackFactory, breaker open", client.name, client.outcome("fallback-open"));
        line("P7", "breakers", client.name, client.outcome("breakers"));
      }

      System.out.println("\n-- 1c transport, not part of the contract");
      for (var client : all) line("", "everything seen", client.name, client.transport.toString());
      for (var client : all) client.proc.close();
    }
  }

  static Proc start(
      Path java,
      String classpath,
      String main,
      Recorder peer,
      String dead,
      String prefix,
      String... more)
      throws Exception {
    var arguments = new ArrayList<>(List.of(more));
    arguments.addAll(
        List.of(
            "-Dfile.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dpeer.url=" + peer.url(),
            "-Ddead.url=" + dead,
            "-Dfeign.prefix=" + prefix,
            "-cp",
            classpath,
            main));
    return new Proc(java, arguments);
  }

  static void requests(Client[] all, String id, String name, String what, boolean fixed) {
    String a = all[0].request(name), b = all[1].request(name), c = all[2].request(name);
    report(id, what, a, b, c);
    var h = all[3].request(name);
    if (!h.equals(a)) line(id, what, "A'", h);
    if (fixed) {
      var f = all[2].request(name + "+");
      line(id, what, "C+", f.equals(b) ? "same as B" : f);
    }
  }

  static void outcomes(Client[] all, String id, String name, String what, String fixed) {
    report(id, what, all[0].outcome(name), all[1].outcome(name), all[2].outcome(name));
    if (fixed != null) line(id, what, "C+", all[2].outcome(fixed));
  }

  static void report(String id, String what, String a, String b, String c) {
    String port = "127\\.0\\.0\\.1:\\d+";
    line(id, what, "A", a);
    line(id, what, "B", b.replaceAll(port, "").equals(a.replaceAll(port, "")) ? "same as A" : b);
    line(id, what, "C", c.replaceAll(port, "").equals(b.replaceAll(port, "")) ? "same as B" : c);
  }

  static void line(String id, String what, String who, String seen) {
    System.out.printf("%-3s %-52s %-2s %s%n", id, what, who, seen);
  }

  /**
   * LAB_BASELINE=dir: the three requests of legacy as raw bytes, for the contract test of the
   * exercise.
   */
  static void record(Client a, Path dir) throws Exception {
    Files.createDirectories(dir);
    for (var name : List.of("alpha", "beta", "gamma")) {
      a.request(name);
      Files.write(dir.resolve(name + ".http"), a.peer.requests.getFirst().raw);
      System.out.println(
          "wrote " + dir.resolve(name + ".http") + "   " + text(a.peer.requests.getFirst()));
    }
    a.proc.close();
  }
}
