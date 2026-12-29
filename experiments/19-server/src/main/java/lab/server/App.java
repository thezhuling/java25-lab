package lab.server;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import com.sun.management.UnixOperatingSystemMXBean;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.lang.ref.Reference;
import java.net.http.HttpClient;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.http2.Http2Protocol;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

/**
 * The server under test, one JVM per variant. It is asked for its numbers over stdin, not over
 * HTTP: when all request threads are busy, a request for the numbers would have to queue as well.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(App.Api.class)
class App {
  static final AtomicInteger inFlight = new AtomicInteger();
  static final Set<Integer> clientPorts = ConcurrentHashMap.newKeySet();
  static final int LIMIT = Integer.getInteger("lab.limit", 0);
  static final Semaphore permits = new Semaphore(LIMIT);

  @RestController
  static class Api {
    private final RestClient downstream;

    Api(RestClient.Builder builder) {
      var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
      downstream = builder.requestFactory(new JdkClientHttpRequestFactory(http)).build();
    }

    /**
     * Holds kb of data while it waits. The limit comes first: a request that waits for a permit
     * must not hold data yet.
     */
    @GetMapping("/work")
    String work(int ms, int kb, HttpServletRequest request) throws InterruptedException {
      clientPorts.add(request.getRemotePort());
      if (LIMIT > 0) permits.acquire();
      inFlight.incrementAndGet();
      try {
        var data = new byte[kb * 1024];
        Thread.sleep(ms);
        Reference.reachabilityFence(
            data); // without it the JIT may let the collector take the array during the wait
        return "%8d %s".formatted(data.length, request.getProtocol());
      } finally {
        inFlight.decrementAndGet();
        if (LIMIT > 0) permits.release();
      }
    }

    /** The same wait, but as a real call. */
    @GetMapping("/call")
    String call(int port, int ms) {
      inFlight.incrementAndGet();
      try {
        return downstream
            .get()
            .uri("http://127.0.0.1:" + port + "/wait?ms=" + ms)
            .retrieve()
            .body(String.class);
      } finally {
        inFlight.decrementAndGet();
      }
    }
  }

  /** There is no Boot property for this one. */
  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> streams() {
    return factory ->
        factory.addConnectorCustomizers(connector -> {
          var n = Integer.getInteger("lab.streams");
          if (n != null)
            for (var p : connector.findUpgradeProtocols())
              if (p instanceof Http2Protocol h2) h2.setMaxConcurrentStreamExecution(n);
        });
  }

  static void run(String[] properties) throws Exception {
    var context =
        new SpringApplicationBuilder(App.class)
            .properties(
                "server.port=0",
                "server.address=127.0.0.1",
                "spring.main.banner-mode=off",
                "logging.level.root=warn",
                "logging.level.org.apache=error",
                "spring.main.log-startup-info=false")
            .run(properties);
    var server = (TomcatWebServer) ((ServletWebServerApplicationContext) context).getWebServer();
    var handler = (AbstractProtocol<?>) server.getTomcat().getConnector().getProtocolHandler();
    System.out.println(
        "R port="
            + server.getPort()
            + " heapMax="
            + Runtime.getRuntime().maxMemory()
            + " files="
            + files());
    while (true) {
      try {
        var line = IO.readln();
        if (line == null) return;
        switch (line) {
          case "count" ->
              System.out.println(
                  "R "
                      + counters()
                      + " connections="
                      + handler.getConnectionCount()
                      + " inFlight="
                      + inFlight
                      + " queued="
                      + (handler.getExecutor()
                              instanceof org.apache.tomcat.util.threads.ThreadPoolExecutor p
                          ? p.getQueue().size()
                          : 0));
          case "live" -> System.out.println("R " + live());
          case "histogram" -> histogram();
          case "ports" -> {
            System.out.println("R ports=" + clientPorts.size());
            clientPorts.clear();
          }
          default -> {
            return;
          }
        }
      } catch (OutOfMemoryError e) {
        // keep this loop alive; the missing answer is noticed on the other side
      }
    }
  }

  /** The biggest classes among the objects that are alive, what jcmd GC.class_histogram prints. */
  static void histogram() throws Exception {
    var text =
        (String)
            ManagementFactory.getPlatformMBeanServer()
                .invoke(
                    new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"),
                    "gcClassHistogram",
                    new Object[] {new String[0]},
                    new String[] {String[].class.getName()});
    text.lines().limit(12).forEach(System.out::println);
    System.out.println("R holding=" + inFlight);
  }

  static long files() {
    return ((UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
        .getMaxFileDescriptorCount();
  }

  static String counters() {
    long gcs = 0, gcMs = 0;
    for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
      if (b.getName().contains("Concurrent")) continue; // young and full collections only
      gcs += b.getCollectionCount();
      gcMs += b.getCollectionTime();
    }
    return "t="
        + System.nanoTime()
        + " cpu="
        + ((OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime()
        + " allocated="
        + ((ThreadMXBean) ManagementFactory.getThreadMXBean()).getTotalThreadAllocatedBytes()
        + " gcs="
        + gcs
        + " gcMs="
        + gcMs
        + " committed="
        + Runtime.getRuntime().totalMemory()
        + " threads="
        + ManagementFactory.getThreadMXBean().getThreadCount();
  }

  /**
   * What is left right after a full collection, so garbage does not count. Requests come and go in
   * waves, so wait for a high one.
   */
  static String live() throws InterruptedException {
    int high = 0;
    for (int i = 0; i < 100; i++) {
      high = Math.max(high, inFlight.get());
      Thread.sleep(3);
    }
    for (int i = 0; i < 300 && inFlight.get() < high * 0.95; i++) Thread.sleep(1);
    int before = inFlight.get();
    System.gc();
    long live =
        ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(p -> p.getType() == MemoryType.HEAP)
            .mapToLong(p -> p.getCollectionUsage().getUsed())
            .sum();
    return "live=" + live + " holding=" + before;
  }
}
