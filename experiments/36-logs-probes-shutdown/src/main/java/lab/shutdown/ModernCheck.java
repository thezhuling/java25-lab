package lab.shutdown;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.springframework.boot.convert.DurationStyle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 36-logs-probes-shutdown
/// ```
///
/// Needs the MySQL of bin/up. Uses its own database lesson_36 and its own containers, all of them
/// are removed afterwards. The profile for JSON logs has to be called json.
class ModernCheck {
  static final String GRACE = "spring.lifecycle.timeout-per-shutdown-phase";
  static final String SEARCH =
      "{\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2031-03-01\",\"adults\":1}";
  static final int SUPPLIERS = 9090;
  static int failed;

  static int run(Path jar) throws Exception {
    sql("drop database if exists lesson_36", "create database lesson_36 character set utf8mb4");
    var suppliers = new Suppliers(0);
    boolean finished = false;
    try {
      int port = suppliers.server.getAddress().getPort();
      plain(jar, port);
      json(jar, port);
      rolling(jar);
      finished = true;
    } catch (Exception e) {
      System.out.println("FAILED  stopped early: " + e);
    } finally {
      sql("drop database if exists lesson_36");
    }
    boolean passed = finished && failed == 0;
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE FAILED");
    return passed ? 0 : 1;
  }

  static List<String> args(String db, int suppliers, String... more) {
    var all =
        new ArrayList<>(
            List.of(
                "--spring.datasource.url=jdbc:mysql://"
                    + db
                    + "/lesson_36?useSSL=false&allowPublicKeyRetrieval=true",
                "--supplier.url=http://127.0.0.1:" + suppliers,
                "--management.endpoints.web.exposure.include=health,env",
                "--management.endpoint.env.show-values=always",
                "--management.tracing.export.enabled=false"));
    all.addAll(List.of(more));
    return all;
  }

  /** No profile: the log stays as it was, probes, the grace period. */
  static void plain(Path jar, int suppliers) throws Exception {
    System.out.println("-- without a profile");
    try (var db = new Forward(13306);
        var modern =
            new Child(
                jar,
                Child.freePort(),
                List.of("-Xmx256m"),
                args(
                    "127.0.0.1:" + db.listener.getLocalPort(),
                    suppliers,
                    "--spring.jpa.hibernate.ddl-auto=update"))) {
      modern.ready();
      search(modern.port);
      Thread.sleep(300);
      check(
          modern.out.stream().noneMatch(l -> l.text().startsWith("{\""))
              && modern.out.stream().anyMatch(l -> l.text().contains("Tomcat started on port")),
          "the log keeps its ordinary format",
          "JSON lines");
      check(
          Http.get(modern.port, "/livez").status() == 200
              && Http.get(modern.port, "/readyz").status() == 200,
          "/livez and /readyz answer 200 on the main port",
          Http.get(modern.port, "/livez") + " and " + Http.get(modern.port, "/readyz"));

      var grace = env(modern.port, GRACE);
      var group = env(modern.port, "supplier.group-timeout");
      var pool = env(modern.port, "spring.datasource.hikari.connection-timeout");
      var least =
          duration(group == null ? "3500ms" : group).plus(duration(pool == null ? "3000" : pool));
      var problem =
          grace == null
              ? "it is not written down"
              : duration(grace).compareTo(least) <= 0
                  ? "too short for the slowest search, " + grace
                  : duration(grace).compareTo(Duration.ofSeconds(25)) > 0
                      ? "too long for the 30 s of Kubernetes, " + grace
                      : null;
      boolean fits = problem == null;
      // the learner has to work out the number, so it is not printed
      check(fits, GRACE + " is written down and fits", problem);

      db.close();
      check(
          Http.get(modern.port, "/actuator/health").status() == 503,
          "the database is down: /actuator/health is 503",
          Http.get(modern.port, "/actuator/health"));
      check(
          Http.get(modern.port, "/actuator/health/liveness").status() == 200,
          "   liveness stays 200, a restart would not repair the database",
          Http.get(modern.port, "/actuator/health/liveness"));
      check(
          Http.get(modern.port, "/actuator/health/readiness").status() == 200,
          "   readiness stays 200, all instances share this database",
          Http.get(modern.port, "/actuator/health/readiness"));

      if (!fits) return;
      // a request that never ends: its body does not arrive
      try (var stuck = Http.connect(modern.port)) {
        stuck
            .getOutputStream()
            .write(
                ("POST /quotes HTTP/1.1\r\nHost: lab\r\nContent-Type: application/json\r\n"
                        + "Content-Length: 100\r\n\r\n{")
                    .getBytes());
        Thread.sleep(500);
        long ms = modern.stop();
        long want = duration(grace).toMillis();
        check(
            ms >= want && ms < want + 8000,
            "a stop waits for a request that hangs, for the grace period and a few seconds of cleaning",
            ms + " ms");
      }
    }
  }

  /** The profile json: every line is JSON. */
  static void json(Path jar, int suppliers) throws Exception {
    System.out.println("-- with the profile json");
    try (var db = new Forward(13306);
        var modern =
            new Child(
                jar,
                Child.freePort(),
                List.of("-Xmx256m"),
                args(
                    "127.0.0.1:" + db.listener.getLocalPort(),
                    suppliers,
                    "--spring.profiles.active=json"))) {
      modern.ready();
      search(modern.port);
      Thread.sleep(300);
      var found = new TreeSet<String>();
      var traces = new ArrayList<String>();
      for (var line : modern.out) {
        var node = parse(line.text());
        if (node == null || !node.path("message").asString("").startsWith("supplier=")) continue;
        values(node).stream().filter(v -> v.matches("[0-9a-f]{32}")).forEach(traces::add);
        found.add(node.path("supplier").asString(""));
      }
      check(
          traces.size() == 3 && Set.copyOf(traces).size() == 1,
          "the three supplier= lines of one search carry the same trace id in a field",
          traces);
      check(
          found.equals(Set.of("alpha", "beta", "gamma")),
          "   and the name of the supplier in a field called supplier",
          found);

      db.close();
      int from = modern.out.size();
      Http.get(modern.port, "/quotes/1");
      Thread.sleep(500);
      var errors = new ArrayList<JsonNode>();
      for (var line : modern.out.subList(from, modern.out.size())) {
        var node = parse(line.text());
        if (node != null && line.text().contains("\\n\\tat ")) errors.add(node);
      }
      check(
          !errors.isEmpty(),
          "an error with a stack trace is one line",
          "no such line among " + (modern.out.size() - from));
      allJson(modern.out, "");
      if (!modern.err.isEmpty())
        System.out.println(
            "        not judged, on stderr: "
                + modern.err.size()
                + " lines, "
                + modern.err.getFirst().text());
    }
  }

  static void allJson(List<Child.Line> lines, String more) {
    var bad = lines.stream().map(Child.Line::text).filter(t -> parse(t) == null).toList();
    check(
        bad.isEmpty() && !lines.isEmpty(),
        "every line on stdout is JSON" + more,
        bad.size() + " of " + lines.size() + " are not, " + (bad.isEmpty() ? "" : bad.getFirst()));
  }

  /** Two instances behind Nginx, restarted one after the other, first out of rotation, then not. */
  static void rolling(Path jar) throws Exception {
    System.out.println("-- rolling restart of two instances behind Nginx");
    try (var cluster =
        new Cluster(
            jar, "  server { listen 80; include /lab/version; }", Child.jar() + ":/lab.jar:ro")) {
      for (var machine : List.of(Cluster.A, Cluster.B))
        Child.start(
            "docker",
            "exec",
            machine,
            "java",
            "-Xmx64m",
            "-jar",
            "/lab.jar",
            "suppliers",
            "" + SUPPLIERS);
      var instances = new TreeMap<String, Child>();
      var logs = new ArrayList<Child.Line>();
      try {
        for (var machine : List.of(Cluster.A, Cluster.B))
          instances.put(machine, instance(cluster, machine));
        for (var c : instances.values()) c.ready();
        var drained = restart(cluster, instances, logs, true);
        check(
            drained.isEmpty(),
            "taken out of Nginx first, then stopped: no request fails",
            count(drained));
        var direct = restart(cluster, instances, logs, false);
        System.out.println(
            "        not judged, the same without taking it out: "
                + (direct.isEmpty() ? "no request failed" : count(direct)));
        for (var c : instances.values()) logs.addAll(c.out);
      } finally {
        for (var c : instances.values()) c.close();
      }
      logs.removeIf(l -> l.text().matches("\\d+")); // the pid that our own shell prints
      allJson(logs, ", also while starting and stopping");
    }
  }

  static Child instance(Cluster cluster, String machine) throws Exception {
    return new Child(
        cluster,
        machine,
        Child.FIRST_PORT,
        List.of("-Xmx256m"),
        args("host.docker.internal:13306", SUPPLIERS, "--spring.profiles.active=json"));
  }

  static String http(String downed) {
    var s = new StringBuilder("  upstream modern {");
    for (var m : List.of(Cluster.A, Cluster.B))
      s.append(
          " server %s:%d fail_timeout=1s%s;"
              .formatted(m, Child.FIRST_PORT, m.equals(downed) ? " down" : ""));
    return s
        + " }\n  server { listen 80; include /lab/version;"
        + " location / { proxy_pass http://modern; } }";
  }

  /** 20 searches and 20 reads per second. Returns what was not answered with 200. */
  static List<String> restart(
      Cluster cluster, TreeMap<String, Child> instances, List<Child.Line> logs, boolean drain)
      throws Exception {
    cluster.reload(http(""));
    long id = 0;
    var m = Pattern.compile("\"id\":(\\d+)").matcher(search(cluster.port).text());
    if (m.find()) id = Long.parseLong(m.group(1));
    var read = "/quotes/" + id;
    var bad = new ConcurrentLinkedQueue<String>();
    var stop = new java.util.concurrent.atomic.AtomicBoolean();
    var sent = new java.util.concurrent.atomic.AtomicInteger();
    var threads = Executors.newVirtualThreadPerTaskExecutor();
    var load =
        threads.submit(() -> {
          for (int i = 0; !stop.get(); i++) {
            boolean post = i % 4 < 2; // two in a row: round robin gives both kinds to both
            threads.submit(() -> {
              var a = post ? search(cluster.port) : Http.get(cluster.port, read);
              sent.incrementAndGet();
              if (a.status() != 200) bad.add((post ? "POST " : "GET ") + a);
            });
            Thread.sleep(25);
          }
          return null;
        });
    Thread.sleep(1500);
    for (var machine : List.of(Cluster.A, Cluster.B)) {
      if (drain) {
        cluster.reload(http(machine));
        Thread.sleep(1000);
      }
      var old = instances.get(machine);
      old.stop();
      logs.addAll(old.out);
      instances.put(machine, instance(cluster, machine).ready());
      if (drain) cluster.reload(http(""));
      Thread.sleep(2500);
    }
    stop.set(true);
    load.get();
    threads.close();
    System.out.println("        " + sent + " requests, both instances restarted");
    return List.copyOf(bad);
  }

  static String count(List<String> bad) {
    var n = new TreeMap<String, Integer>();
    for (var b : bad) n.merge(b, 1, Integer::sum);
    return bad.size() + " failed " + n;
  }

  static Http.Answer search(int port) {
    return Http.send(port, "POST", "/quotes", "Content-Type: application/json\r\n", SEARCH);
  }

  /** Null if the property is not set anywhere. */
  static String env(int port, String name) {
    var m =
        Pattern.compile("\"property\":\\{[^}]*?\"value\":\"?([^\",}]*)")
            .matcher(Http.get(port, "/actuator/env/" + name).text());
    return m.find() ? m.group(1) : null;
  }

  static Duration duration(String text) {
    return DurationStyle.detectAndParse(text);
  }

  static JsonNode parse(String line) {
    try {
      var node = JsonMapper.shared().readTree(line);
      return node.isObject() ? node : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** The values of all fields but the message. */
  static List<String> values(JsonNode node) {
    var all = new ArrayList<String>();
    for (var e : node.properties())
      if (e.getValue().isObject()) all.addAll(values(e.getValue()));
      else if (!e.getKey().contains("message")) all.add(e.getValue().asString(""));
    return all;
  }

  static void sql(String... statements) throws Exception {
    try (var c =
            DriverManager.getConnection(
                "jdbc:mysql://127.0.0.1:13306/?useSSL=false&allowPublicKeyRetrieval=true",
                "root",
                "lab");
        var s = c.createStatement()) {
      for (var statement : statements) s.execute(statement);
    }
  }

  static void check(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println((ok ? "ok      " : "FAILED  ") + what + (ok ? "" : ", saw " + seen));
  }
}
