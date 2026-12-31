package lab.webflux;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import reactor.blockhound.BlockHound;
import reactor.blockhound.BlockingOperationError;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.HttpResources;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

/** Optional: a small connection pool, stack traces, context propagation, BlockHound. */
class Extras {
  static void run(Upstream upstream) throws Exception {
    Main.title("extras");
    var port = "" + upstream.port();
    Main.together(
        () -> child("P8 pool", "-XX:ActiveProcessorCount=4", "pool", port),
        () -> context(upstream, "limited"),
        () -> context(upstream, "auto"),
        () -> child("P8 BlockHound, no JVM option", "hound"),
        () ->
            child(
                "P8 BlockHound, -XX:+AllowRedefinitionToAddDeleteMethods",
                "-XX:+AllowRedefinitionToAddDeleteMethods",
                "hound"));
    System.out.println();
    Main.together(
        () -> child("stack trace, nothing added", "stack", "none"),
        () -> child("stack trace, checkpoint(\"supplier alpha\")", "stack", "checkpoint"),
        () -> child("stack trace, Hooks.onOperatorDebug()", "stack", "hook"));
  }

  static String context(Upstream upstream, String mode) throws Exception {
    try (var app =
        Proc.app(
            upstream.port(),
            Main.TYPE + "reactive",
            "--spring.reactor.context-propagation=" + mode)) {
      return "P8 context-propagation=" + mode + ": " + app.get("/context").body();
    }
  }

  static String child(String title, String... arguments) throws Exception {
    var command = new ArrayList<String>();
    int main = 0;
    if (arguments[0].startsWith("-")) command.add(arguments[main++]);
    command.addAll(List.of("-cp", Proc.classPath(), "lab.webflux.Main", "extras-child"));
    command.addAll(List.of(arguments).subList(main, arguments.length));
    try (var proc = new Proc(command)) {
      var lines = new StringBuilder(title);
      for (var l : proc.output())
        if (l.startsWith("| ")) lines.append("\n   ").append(l.substring(2));
      return lines.toString();
    }
  }

  static void child(String[] args) throws Exception {
    switch (args[0]) {
      case "pool" -> pool(Integer.parseInt(args[1]));
      case "hound" -> hound();
      default -> stack(args[1]);
    }
    System.exit(0);
  }

  static void show(Object line) {
    System.out.println("| " + line);
  }

  static void pool(int port) {
    var small =
        ConnectionProvider.builder("small").maxConnections(10).pendingAcquireMaxCount(20).build();
    var client = HttpClient.create(small).baseUrl("http://127.0.0.1:" + port);
    long t = System.nanoTime();
    var counted = new TreeMap<String, Integer>();
    Flux.range(0, 40)
        .flatMap(
            i ->
                client
                    .get()
                    .uri("/wait?ms=300&id=pool" + i)
                    .responseContent()
                    .aggregate()
                    .asString()
                    .onErrorResume(e -> Mono.just(e.toString())),
            40)
        .toIterable()
        .forEach(r -> counted.merge(r, 1, Integer::sum));
    show("10 connections, 20 may wait, 40 requests of 300 ms at once:");
    counted.forEach((result, n) -> show(n + " x " + result));
    show(
        "the last one after " + (System.nanoTime() - t) / 1_000_000 + " ms, 3 x 300 = 900 at best");
    show(
        "limits per address if you set none, with %d processors: shared client %d, own provider %d"
            .formatted(
                Runtime.getRuntime().availableProcessors(),
                HttpResources.get().maxConnections(),
                ConnectionProvider.builder("own").build().maxConnections()));
  }

  static void hound() throws Exception {
    App.createSlow();
    try {
      BlockHound.install();
      show("installed");
    } catch (Throwable e) {
      show("install fails: " + e);
    }
    look(
        "Thread.sleep",
        () -> {
          Thread.sleep(10);
          return "";
        });
    look("H2, a query that sleeps 100 ms", () -> App.query(100));
    look("H2 in memory, SELECT 1", Extras::selectOne);
  }

  /** Blocking by its interface, but nothing in it ever waits. */
  static String selectOne() throws Exception {
    try (var c = DriverManager.getConnection(App.DB);
        var s = c.createStatement()) {
      return "" + s.execute("SELECT 1");
    }
  }

  /** On a thread that must not block. */
  static void look(String what, Callable<String> blocking) {
    try {
      Mono.fromCallable(blocking).subscribeOn(Schedulers.parallel()).block(Duration.ofSeconds(10));
      show(what + ": not detected");
    } catch (Throwable e) {
      for (Throwable c = e; c != null; c = c.getCause())
        if (c instanceof BlockingOperationError) {
          show(what + ": " + c.getMessage() + ", arrives as " + App.chain(e));
          return;
        }
      show(what + ": another error, " + e);
    }
  }

  /** The supplier whose answer cannot be parsed. */
  static Mono<Integer> price(String answer) {
    return Mono.just(answer).map(Integer::parseInt).filter(cents -> cents > 0);
  }

  static void stack(String mode) {
    if (mode.equals("hook")) Hooks.onOperatorDebug();
    var price = price("sold out");
    if (mode.equals("checkpoint")) price = price.checkpoint("supplier alpha");
    try {
      price.subscribeOn(Schedulers.parallel()).block();
    } catch (Exception e) {
      var text = new StringWriter();
      e.printStackTrace(new PrintWriter(text));
      var lines = text.toString().lines().toList();
      show(lines.getFirst());
      show("of " + lines.size() + " lines, these name our code or an operator that was marked:");
      lines.stream()
          .filter(l ->
              l.contains("lab.webflux.Extras")
                  || l.contains("checkpoint")
                  || l.contains("|_")
                  || l.contains("*__")
                  || l.contains("ssembly"))
          .map(String::strip)
          .limit(12)
          .forEach(Extras::show);
    }
  }
}
