package lab.ecosystem;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/** Refresh, an outage, a start without the server, authentication, and the warnings. */
class Nacos {
  static final String IMAGE = "nacos/nacos-server:v3.1.1-slim";
  private static final String ROW = "spring-cloud-starter-alibaba-nacos-*";
  private static final int TOKEN_SECONDS = 10;

  private final Section s;
  private final Map<String, String> env;

  private Nacos(Section s, Map<String, String> env) {
    this.s = s;
    this.env = env;
  }

  static void run(Section s) throws Exception {
    var port = Docker.freePair();
    s.info("", "server up after", server(port, Map.of("NACOS_AUTH_ENABLE", "false")));
    var nacos = new Nacos(s, Map.of("LAB_NACOS", "127.0.0.1:" + port));
    nacos.open();
    Docker.remove("nacos");
    withPassword(s, port);
    Docker.remove("nacos");
  }

  /** Starts the server on two fixed ports and returns how long that took. */
  static String server(int port, Map<String, String> auth) throws Exception {
    var env = new LinkedHashMap<String, String>();
    env.put("MODE", "standalone");
    // required by 3.x even with authentication off
    env.put("NACOS_AUTH_TOKEN", Main.secret());
    env.put("NACOS_AUTH_IDENTITY_KEY", "lab" + Main.secret().replaceAll("[^a-zA-Z]", ""));
    env.put("NACOS_AUTH_IDENTITY_VALUE", Main.secret());
    env.put("JVM_XMS", "384m");
    env.put("JVM_XMX", "384m");
    env.put("JVM_XMN", "128m");
    env.putAll(auth);
    // the client derives the gRPC port, HTTP port + 1000
    Docker.run("nacos", "900m", Map.of(port, 8848, port + 1000, 9848), env, IMAGE);
    return "%.0f s".formatted(ready());
  }

  static double ready() throws Exception {
    return Docker.waitUntil(
        "nacos", 120, "curl", "-fs", "http://127.0.0.1:8080/v3/console/health/readiness");
  }

  private Child tool() throws Exception {
    return new Child(new Child.Setup("nacos", "NacosTool", env)).ready();
  }

  private Child.Setup app(String... more) {
    return new Child.Setup("nacos", "NacosApp", Main.with(env, more));
  }

  private void open() throws Exception {
    try (var tool = tool()) {
      tool.ask("publish 10");
      tool.ask("register rates");
      try (var a = new Child(app()).ready()) {
        refresh(tool, a);
        precedence();
        byName(a);
        outage(tool, a);
        logs(a);
        s.warnings(a);
      }
      unsafeDenied(tool);
    }
  }

  // ---- refresh

  private void refresh(Child tool, Child a) throws Exception {
    s.info("P1", "lab.limit is 10 at the start", a.ask("values"));
    tool.ask("publish 20");
    // the positive control: once the Environment has the new value, the others had their chance
    var seconds = Main.await(20, () -> a.ask("value Environment").equals("20"));
    Thread.sleep(1000);
    s.need(ROW, "P1", "new value 20 reaches the Environment", seconds >= 0, after(seconds));
    for (var bean : List.of("@RefreshScope+@Value", "mutable class"))
      s.need(ROW, "P1", bean, a.ask("value " + bean).equals("20"), a.ask("value " + bean));
    for (var bean : List.of("@Value", "record"))
      s.info("P1", bean + ", injected at startup", a.ask("value " + bean));
    try (var broken = new Child(app(), "--lab.default-proxy=true")) {
      s.info("P2", "record with a plain @RefreshScope", broken.answer(60));
    }
    for (var bean :
        List.of(
            "@RefreshScope+immutable class",
            "@RefreshScope+record behind interface",
            "record from ObjectProvider")) s.info("P2", bean, a.ask("value " + bean));
    // the second one has no mutable class, only beans in the refresh scope and records
    try (var scoped = new Child(app("LAB_NAME", "scoped"), "--lab.mutable=false").ready()) {
      for (var value : List.of("abc", "30")) {
        tool.ask("publish " + value);
        for (var app : List.of(a, scoped)) {
          Main.await(20, () -> app.ask("value Environment").equals(value));
          Thread.sleep(1000);
          s.info(
              "P3",
              value
                  + " published for an int, "
                  + (app == a ? "with" : "without")
                  + " the mutable class",
              app.ask("values"));
        }
      }
    }
    failedRefresh(a);
  }

  /** The same key in a profile file of the service. Not predicted. */
  private void precedence() throws Exception {
    try (var app = new Child(app(), "--spring.profiles.active=local").ready();
        var remote =
            new Child(app("LAB_QUERY", "?preference=remote"), "--spring.profiles.active=local")
                .ready()) {
      s.info(
          "",
          "application-local.yml has 99, Nacos has 30",
          "default "
              + app.ask("value Environment")
              + ", with ?preference=remote "
              + remote.ask("value Environment"));
    }
  }

  /** The client cuts the stack trace, so the missing "Refresh keys changed" is the evidence. */
  private void failedRefresh(Child a) {
    var log = List.copyOf(a.log);
    var rebinder = a.line("ConfigurationPropertiesRebinder.rebind(");
    s.info(
        "P3",
        "with the mutable class, three values published",
        log.stream().filter(l -> l.contains("Refresh keys changed")).count()
            + " refreshes completed, "
            + log.stream().filter(l -> l.contains("[notify-error]")).count()
            + " ended with an exception "
            + (rebinder == null ? "" : rebinder.strip()));
  }

  // ---- calls by service name

  private void byName(Child a) throws Exception {
    var b = new Child(app("LAB_SHUTDOWN_WAIT", "10000")).ready();
    Main.await(20, () -> a.ask("instances quotes").equals("2"));
    var calls = a.ask("call 10");
    s.need(
        ROW,
        "",
        "HTTP Service Client by name, 10 calls on two instances",
        !calls.contains("Exception") && calls.contains(","),
        "port=calls " + calls);
    // the same caller without the cache of Spring Cloud LoadBalancer
    var uncached =
        new Child(app("LAB_NAME", "caller"), "--spring.cloud.loadbalancer.cache.enabled=false")
            .ready();
    uncached.ask("call 4");
    b.close();
    var gone = Main.await(20, () -> a.ask("instances quotes").equals("1"));
    var start = System.nanoTime();
    double last = -1, lastUncached = -1;
    // the cache lives for 35 s
    while (Main.since(start) < 38 && Main.since(start) - last < 8) {
      if (a.ask("call 2").contains("Exception")) last = Main.since(start);
      if (uncached.ask("call 2").contains("Exception")) lastUncached = Main.since(start);
      Thread.sleep(500);
    }
    uncached.close();
    s.info(
        "",
        "one instance shut down in order, out of the discovery client " + after(gone),
        "last failed call " + after(last) + "; load balancer cache off: " + after(lastUncached));
    s.control(
        ROW,
        "",
        "a name nobody registered",
        a.ask("instances nobody").equals("0"),
        a.ask("instances nobody") + " instances");
  }

  // ---- the server goes away and comes back

  private void outage(Child tool, Child a) throws Exception {
    // every start below gets a home directory without a snapshot, except the last one
    var known = Main.temp("snapshot");
    copy(a.home.resolve("nacos"), known.resolve("nacos"));
    Docker.stop("nacos");
    Thread.sleep(2000);
    var limit = a.ask("value mutable class");
    s.need(ROW, "P4", "server down: bound value", limit.equals("30"), limit);
    var instances = a.ask("instances quotes");
    s.need(ROW, "P4", "server down: a service looked up before", instances.equals("1"), instances);
    var calls = a.ask("call 4");
    s.need(ROW, "P4", "server down: call by name", !calls.contains("Exception"), calls);
    s.info("P4", "server down: a service never looked up", a.ask("instances rates"));
    s.info("P4", "server down: getConfig of the client", a.ask("read"));

    var noDiscovery = "--spring.cloud.nacos.discovery.enabled=false";
    var cases = new LinkedHashMap<String, Child>();
    cases.put("import required, discovery off", new Child(app(), noDiscovery));
    cases.put("import required, discovery on", new Child(app()));
    cases.put("optional:, discovery off", new Child(app("LAB_OPTIONAL", "optional:"), noDiscovery));
    cases.put("optional:, discovery on", new Child(app("LAB_OPTIONAL", "optional:")));
    var late =
        new Child(
            app("LAB_OPTIONAL", "optional:", "LAB_NAME", "late"),
            "--spring.cloud.nacos.discovery.fail-fast=false");
    cases.put("optional:, discovery fail-fast=false", late);
    cases.put(
        "import required, discovery off, snapshot from an earlier run",
        new Child(app().home(known), noDiscovery));
    for (var c : cases.entrySet())
      s.info("P5", "server down, " + c.getKey(), started(c.getValue()));

    var start = System.nanoTime();
    Docker.start("nacos");
    s.info("P4", "server back up after", "%.0f s".formatted(ready()));
    var up = System.nanoTime();
    var registered = Main.await(60, () -> tool.ask("instances quotes").equals("1"));
    s.need(ROW, "P4", "registered again, seen by a new client", registered >= 0, after(registered));
    var published = Main.await(60, () -> tool.ask("publish 40").equals("true"));
    var pushed = Main.await(60, () -> a.ask("value mutable class").equals("40"));
    s.need(
        ROW,
        "P4",
        "a value published after the outage arrives",
        pushed >= 0,
        after(pushed) + " (published " + after(published) + ")");
    s.info(
        "P5",
        "started without the server: registers itself",
        after(Main.await(30, () -> tool.ask("instances late").equals("1"))));
    var arrived = Main.await(30, () -> late.ask("value Environment").equals("40"));
    s.info("P5", "started without the server: gets the configuration", after(arrived));
    tool.ask("publish 50");
    var next = Main.await(20, () -> late.ask("value Environment").equals("50"));
    s.info("P5", "started without the server: gets the next change", after(next));
    s.info(
        "P4",
        "from the start of the server to here",
        "%.0f s, server ready at %.0f s"
            .formatted(Main.since(start), Main.since(start) - Main.since(up)));
    closeAll(cases.values());
  }

  private static void closeAll(Collection<Child> children) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var c : children)
        executor.submit(() -> {
          c.close();
          return null;
        });
    }
  }

  private static String started(Child child) throws Exception {
    var start = System.nanoTime();
    try {
      var answer = child.answer(90);
      if (answer.startsWith("FAILED")) return "did not start, " + answer.substring(7);
      return "started, lab.limit="
          + child.ask("value Environment")
          + (child.line("is empty") == null ? "" : ", WARN in the log: config is empty");
    } catch (IllegalStateException e) {
      return "after %.0f s: %s"
          .formatted(Main.since(start), e.getMessage().lines().findFirst().orElse(""));
    }
  }

  // ---- warnings

  private void logs(Child a) throws Exception {
    // the application swallows the message, its logging is not set up yet; the plain client shows
    // it
    for (var module : List.of("nacos", "nacos-next"))
      try (var client = new Child(new Child.Setup(module, "NacosTool", env)).ready()) {
        client.ask("instances quotes");
        s.info(
            "P7",
            (module.equals("nacos") ? "client 3.1.1" : "client 3.3.1") + ", its own logging",
            Objects.requireNonNullElse(client.line("Configuration of Nacos fail"), "no message")
                    .replaceAll("^.*NacosLogging -- ", "")
                + "; files under ~/logs: "
                + files(client.home.resolve("logs")));
      }
    s.info("P7", "application, files under ~/logs", "" + files(a.home.resolve("logs")));
    s.info(
        "P7",
        "lines of the client in the log of the application",
        List.copyOf(a.log).stream()
                .filter(l -> l.contains("a.n.") || l.contains("nacos.client"))
                .count()
            + " of "
            + a.log.size());
  }

  private static List<String> files(Path folder) throws Exception {
    if (!Files.isDirectory(folder)) return List.of();
    try (var files = Files.walk(folder)) {
      return files.filter(Files::isRegularFile).map(f -> f.getFileName() + "").sorted().toList();
    }
  }

  /**
   * What JEP 498 plans as the default of a later JDK, with the client of today and the next one.
   */
  private void unsafeDenied(Child tool) throws Exception {
    var deny = "--sun-misc-unsafe-memory-access=deny";
    denied(tool, "client 3.1.1", "nacos", 60, deny);
    denied(tool, "client 3.3.1", "nacos-next", 61, deny);
    denied(tool, "client 3.3.1, nothing denied", "nacos-next", 62);
  }

  private void denied(Child tool, String what, String module, int value, String... options)
      throws Exception {
    var setup = new Child.Setup(module, "NacosApp", Main.with(env, "LAB_NAME", "strict"));
    try (var d = new Child(setup.jvm(options))) {
      var answer = d.answer(60);
      if (answer.startsWith("READY")) {
        var registered = Main.await(10, () -> tool.ask("instances strict").equals("1"));
        tool.ask("publish " + value);
        var pushed = Main.await(20, () -> d.ask("value mutable class").equals("" + value));
        answer = "started, registered " + after(registered) + ", new value " + after(pushed);
      } else {
        var why = d.line("Could not initialize class");
        if (why != null) answer += ", " + why.substring(why.indexOf("Could not initialize class"));
      }
      var denied = options.length > 0 ? "sun.misc.Unsafe memory access denied, " : "";
      s.info("P7", denied + what, answer);
      if (options.length == 0) s.warnings(d);
    }
  }

  // ---- authentication

  private static void withPassword(Section s, int port) throws Exception {
    s.info(
        "P6",
        "second server, authentication on, tokens valid for " + TOKEN_SECONDS + " s, up after",
        server(
            port,
            Map.of(
                "NACOS_AUTH_ENABLE",
                "true",
                "NACOS_AUTH_TOKEN_EXPIRE_SECONDS",
                "" + TOKEN_SECONDS)));
    var password = Main.secret();
    var admin =
        post(
            "http://127.0.0.1:" + port + "/nacos/v3/auth/user/admin", Map.of("password", password));
    if (!admin.startsWith("200"))
      throw new IllegalStateException(
          "setting the first password: " + admin.replace(password, "***"));
    var env =
        Map.of("LAB_NACOS", "127.0.0.1:" + port, "LAB_USER", "nacos", "LAB_PASSWORD", password);
    var nacos = new Nacos(s, env);
    try (var tool = nacos.tool()) {
      if (Main.await(20, () -> tool.ask("publish 10").equals("true")) < 0)
        throw new IllegalStateException("publishing: " + tool.ask("publish 10"));
      var wrong = Main.secret();
      var cases = new LinkedHashMap<String, Child>();
      cases.put("wrong password", new Child(nacos.app("LAB_PASSWORD", wrong)));
      cases.put(
          "wrong password, optional:",
          new Child(nacos.app("LAB_PASSWORD", wrong, "LAB_OPTIONAL", "optional:")));
      cases.put("no user", new Child(nacos.app("LAB_USER", "", "LAB_PASSWORD", "")));
      cases.put(
          "wrong password, optional:, discovery off",
          new Child(
              nacos.app("LAB_PASSWORD", wrong, "LAB_OPTIONAL", "optional:"),
              "--spring.cloud.nacos.discovery.enabled=false"));
      // the same server, asked over HTTP with one token that nobody renews
      var http = "http://127.0.0.1:" + port + "/nacos/v3/";
      var login = post(http + "auth/user/login", Map.of("username", "nacos", "password", password));
      var token = login.replaceAll("(?s).*\"accessToken\":\"([^\"]+)\".*", "$1");
      var read =
          http
              + "client/cs/config?dataId=lesson42.yaml&groupName=DEFAULT_GROUP&accessToken="
              + token;
      var fresh = get(read);
      try (var right = new Child(nacos.app()).ready()) {
        var value = right.ask("value Environment");
        s.need(ROW, "P6", "right password", value.equals("10"), "started, lab.limit=" + value);
        var start = System.nanoTime();
        for (var c : cases.entrySet()) {
          var outcome = started(c.getValue());
          if (c.getKey().contains("optional")) s.info("P6", c.getKey(), outcome);
          else s.control(ROW, "P6", c.getKey(), !outcome.contains("lab.limit=10"), outcome);
        }
        closeAll(cases.values());
        var wait = 3 * TOKEN_SECONDS - Main.since(start);
        if (wait > 0) Thread.sleep((long) (wait * 1000));
        s.control(
            ROW,
            "P6",
            "a token that is not renewed, status at first and now",
            fresh == 200 && get(read) == 403,
            fresh + " and " + get(read));
        tool.ask("publish 20");
        var arrived = Main.await(20, () -> right.ask("value mutable class").equals("20"));
        s.need(
            ROW,
            "P6",
            "a new value after three token lifetimes",
            arrived >= 0,
            after(arrived) + ", read past the Environment: " + right.ask("read"));
      }
    }
  }

  private static int get(String url) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client
          .send(HttpRequest.newBuilder(URI.create(url)).build(), BodyHandlers.discarding())
          .statusCode();
    }
  }

  private static String post(String url, Map<String, String> form) throws Exception {
    var body =
        form.entrySet().stream()
            .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              HttpRequest.newBuilder(URI.create(url))
                  .header("Content-Type", "application/x-www-form-urlencoded")
                  .POST(HttpRequest.BodyPublishers.ofString(body))
                  .build(),
              BodyHandlers.ofString());
      return response.statusCode() + " " + response.body();
    }
  }

  private static String after(double seconds) {
    return seconds < 0
        ? "never"
        : seconds < 1 ? "within 1 s" : "after about %.0f s".formatted(seconds);
  }

  private static void copy(Path from, Path to) throws Exception {
    try (var files = Files.walk(from)) {
      for (var f : files.toList()) {
        var target = to.resolve(from.relativize(f).toString());
        if (Files.isDirectory(f)) Files.createDirectories(target);
        else Files.copy(f, target);
      }
    }
  }
}
