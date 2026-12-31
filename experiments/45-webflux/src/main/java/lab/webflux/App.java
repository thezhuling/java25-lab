package lab.webflux;

import io.micrometer.context.ContextRegistry;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.net.http.HttpClient;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.management.ObjectName;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/// The service under test. One jar, one controller; the parent process chooses the web stack.
///
/// It prints `E [time] [text]` when something happens and `R [answer]` to a command on stdin.
@SpringBootApplication
@RestController
public class App {
  static final ThreadLocal<String> REGISTERED = new ThreadLocal<>(),
      FORGOTTEN = new ThreadLocal<>();
  static final AtomicInteger PRODUCED = new AtomicInteger();
  static final String DB = "jdbc:h2:mem:lab;DB_CLOSE_DELAY=-1";

  private final WebClient web;
  private final RestClient rest;

  App(WebClient.Builder builder) {
    var upstream = "http://127.0.0.1:" + Integer.getInteger("lab.upstream");
    web = builder.baseUrl(upstream).build();
    // named here, because with Reactor Netty on the class path Boot might choose that one
    var jdk = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    rest =
        RestClient.builder()
            .baseUrl(upstream)
            .requestFactory(new JdkClientHttpRequestFactory(jdk))
            .build();
  }

  static void event(String text) {
    System.out.println("E " + System.currentTimeMillis() + " " + text);
  }

  private Mono<String> call(String id, int ms) {
    return web.get()
        .uri("/wait?ms={ms}&id={id}", ms, id + "-" + ms)
        .retrieve()
        .bodyToMono(String.class);
  }

  // ---- streaming

  /** Whoever answers first is sent first. With beat > 0 a comment goes out in between. */
  @GetMapping(path = "/first", produces = "text/event-stream")
  Flux<ServerSentEvent<String>> first(@RequestParam String id, @RequestParam int beat) {
    var data =
        Flux.merge(call(id, 100), call(id, 300), call(id, 8000))
            .map(body -> ServerSentEvent.builder(body).build())
            .doOnCancel(() -> event(id + " cancel " + cancelledBy()));
    if (beat == 0) return data;
    return data.publish(shared ->
        Flux.merge(
            shared,
            Flux.interval(Duration.ofMillis(beat))
                .onBackpressureDrop()
                .map(_ -> ServerSentEvent.<String>builder().comment("beat").build())
                .takeUntilOther(shared.ignoreElements())));
  }

  /** The frames that belong to the network layer or to Spring MVC. */
  private static String cancelledBy() {
    var frames =
        StackWalker.getInstance()
            .walk(all ->
                all.filter(f ->
                        f.getClassName().startsWith("reactor.netty.")
                            || f.getClassName().contains("AbstractChannel")
                            || f.getClassName().contains("ReactiveTypeHandler"))
                    .map(f ->
                        f.getClassName().replaceAll(".*\\.", "")
                            + "."
                            + f.getMethodName()
                            + ":"
                            + f.getLineNumber())
                    .toList());
    return String.join(" <- ", frames);
  }

  /** Never waits, so only the reader can slow it down. */
  @GetMapping(path = "/fast", produces = "text/event-stream")
  Flux<ServerSentEvent<String>> fast() {
    var item = ServerSentEvent.builder("x".repeat(64 * 1024)).build();
    return Flux.generate(sink -> {
      PRODUCED.incrementAndGet();
      sink.next(item);
    });
  }

  /** Nothing but heartbeats, until one of them fails. MVC only. */
  @GetMapping("/beats")
  SseEmitter beats(@RequestParam String id, @RequestParam int every) {
    var emitter = new SseEmitter(60_000L);
    beat(emitter, id, every);
    return emitter;
  }

  private static Thread beat(SseEmitter emitter, String id, int every) {
    return Thread.startVirtualThread(() -> {
      try {
        while (true) {
          Thread.sleep(every);
          emitter.send(SseEmitter.event().comment("beat"));
          event(id + " beat ok");
        }
      } catch (InterruptedException e) {
        event(id + " beat stopped");
      } catch (Exception e) {
        event(id + " beat failed " + chain(e));
      }
    });
  }

  /** A blocking call to a slow supplier, with heartbeats next to it. MVC only. */
  @GetMapping("/emitter")
  SseEmitter emitter(@RequestParam String id, @RequestParam boolean interrupt) {
    var emitter = new SseEmitter(60_000L);
    var caller =
        Thread.ofVirtual()
            .unstarted(() -> {
              try {
                rest.get().uri("/wait?ms=8000&id={id}", id + "-8000").retrieve().body(String.class);
                event(id + " call returned");
              } catch (Exception e) {
                event(id + " call failed " + chain(e));
              }
            });
    emitter.onCompletion(() -> {
      event(id + " completion");
      if (interrupt) caller.interrupt();
    });
    caller.start();
    beat(emitter, id, 500);
    return emitter;
  }

  static String chain(Throwable e) {
    var text = new StringBuilder(e.getClass().getSimpleName());
    for (var c = e.getCause(); c != null; c = c.getCause())
      text.append(" <- ").append(c.getClass().getSimpleName());
    return text.toString();
  }

  // ---- blocking

  static String sleep() throws InterruptedException {
    Thread.sleep(1500);
    return Thread.currentThread().toString();
  }

  /** What the SQL function SLOW runs. */
  public static String slow(int ms) throws InterruptedException {
    Thread.sleep(ms);
    return Thread.currentThread().toString();
  }

  static String query(int ms) throws Exception {
    try (var c = DriverManager.getConnection(DB);
        var s = c.createStatement();
        var rows = s.executeQuery("SELECT SLOW(" + ms + ")")) {
      rows.next();
      return rows.getString(1);
    }
  }

  static void createSlow() throws Exception {
    try (var c = DriverManager.getConnection(DB);
        var s = c.createStatement()) {
      s.execute("CREATE ALIAS SLOW FOR \"lab.webflux.App.slow(int)\"");
    }
    query(1);
  }

  @GetMapping("/ping")
  Mono<String> ping() {
    return Mono.just("pong");
  }

  @GetMapping("/string/sleep")
  String stringSleep() throws Exception {
    return sleep();
  }

  @GetMapping("/mono/sleep")
  Mono<String> monoSleep() {
    return Mono.fromCallable(App::sleep);
  }

  @GetMapping("/mono/block")
  Mono<String> monoBlock() {
    return Mono.fromCallable(() -> call("block", 1500).block());
  }

  @GetMapping("/mono/jdbc")
  Mono<String> monoJdbc() {
    return Mono.fromCallable(() -> query(1500));
  }

  @GetMapping("/mono/jdbc/elastic")
  Mono<String> monoJdbcElastic() {
    return Mono.fromCallable(() -> query(1500)).subscribeOn(Schedulers.boundedElastic());
  }

  // ---- context propagation

  @GetMapping("/context")
  Mono<String> context() {
    return Mono.delay(Duration.ofMillis(20))
        .map(_ ->
            "registered=%s forgotten=%s on %s"
                .formatted(REGISTERED.get(), FORGOTTEN.get(), Thread.currentThread().getName()))
        .contextWrite(c -> c.put("lab.trace", "trace-1").put("lab.forgotten", "trace-1"));
  }

  // ---- live heap: the only difference between these two is block()

  @GetMapping("/held/string")
  String heldString() {
    return held().block();
  }

  @GetMapping("/held/mono")
  Mono<String> heldMono() {
    return held();
  }

  private Mono<String> held() {
    return web.get().uri("/hold").retrieve().bodyToMono(String.class);
  }

  // ----

  static void run(String[] properties) throws Exception {
    ContextRegistry.getInstance().registerThreadLocalAccessor("lab.trace", REGISTERED);
    createSlow();
    var context =
        new SpringApplicationBuilder(App.class)
            .properties(
                "server.port=0",
                "server.address=127.0.0.1",
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false",
                "logging.level.root=warn")
            .run(properties);
    var server = ((WebServerApplicationContext) context).getWebServer();
    System.out.println("R " + server.getPort() + " " + server.getClass().getSimpleName());
    while (true) {
      var line = IO.readln();
      if (line == null) System.exit(0); // the parent is gone
      System.out.println(
          "R "
              + switch (line) {
                case "produced" -> PRODUCED.get();
                case "live" -> live();
                case "chunks" -> chunks();
                default -> "unknown command " + line;
              });
    }
  }

  /** What is left right after a full collection, in bytes. */
  static long live() {
    System.gc();
    System.gc();
    return ManagementFactory.getMemoryPoolMXBeans().stream()
        .filter(p -> p.getType() == MemoryType.HEAP)
        .mapToLong(p -> p.getCollectionUsage().getUsed())
        .sum();
  }

  /** Bytes of the live objects that hold the stacks of waiting virtual threads. */
  static long chunks() throws Exception {
    var histogram =
        (String)
            ManagementFactory.getPlatformMBeanServer()
                .invoke(
                    new ObjectName("com.sun.management:type=DiagnosticCommand"),
                    "gcClassHistogram",
                    new Object[] {new String[0]},
                    new String[] {String[].class.getName()});
    return histogram
        .lines()
        .map(l -> List.of(l.trim().split("\\s+")))
        .filter(l -> l.size() > 3 && l.get(3).equals("jdk.internal.vm.StackChunk"))
        .mapToLong(l -> Long.parseLong(l.get(2)))
        .sum();
  }
}
