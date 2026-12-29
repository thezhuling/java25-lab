package lab.httpclient;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.coyote.http2.Http2Protocol;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tomcat on virtual threads. It counts what the client cannot know: connections, and how many
 * requests were here at once.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(Server.Api.class)
class Server {
  /** A connection is told by the port the client used for it. */
  static final Set<Integer> window = ConcurrentHashMap.newKeySet(), known = new HashSet<>();

  static final AtomicInteger now = new AtomicInteger(),
      peak = new AtomicInteger(),
      requests = new AtomicInteger(),
      upgrades = new AtomicInteger();
  static final AtomicLong nanos = new AtomicLong(), sent = new AtomicLong();

  @RestController
  static class Api {
    @GetMapping("/wait")
    String wait(int ms, HttpServletRequest request) throws InterruptedException {
      window.add(request.getRemotePort());
      if (request.getHeader("Upgrade") != null) upgrades.incrementAndGet();
      requests.incrementAndGet();
      peak.accumulateAndGet(now.incrementAndGet(), Math::max);
      long t = System.nanoTime();
      try {
        if (ms > 0) Thread.sleep(ms);
        return "ok";
      } finally {
        nanos.addAndGet(System.nanoTime() - t);
        now.decrementAndGet();
      }
    }

    /** No Content-Length: the client cannot know in advance how much is coming. */
    @GetMapping("/big")
    void big(int mb, HttpServletResponse response) throws IOException {
      var chunk = new byte[64 * 1024];
      var out = response.getOutputStream();
      for (int i = 0; i < mb * 16; i++) {
        out.write(chunk);
        sent.addAndGet(chunk.length);
      }
    }
  }

  /**
   * There are no Boot properties for these two. 1000 streams may run, so that only the advertised
   * limit counts.
   */
  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> streams() {
    return factory ->
        factory.addConnectorCustomizers(connector -> {
          for (var p : connector.findUpgradeProtocols())
            if (p instanceof Http2Protocol h2) {
              h2.setMaxConcurrentStreamExecution(1000);
              h2.setMaxConcurrentStreams(
                  Integer.getInteger("lab.streams", 100)); // 100 is Tomcat's default
            }
        });
  }

  public static void main(String[] args) throws Exception {
    var context =
        (ServletWebServerApplicationContext) new SpringApplicationBuilder(Server.class).run(args);
    Proc.serve(
        "port=" + context.getWebServer().getPort(),
        words -> {
          int opened = 0;
          for (int port : window) if (known.add(port)) opened++;
          int n = requests.getAndSet(0);
          var answer =
              "used=%d|opened=%d|peak=%d|requests=%d|upgrades=%d|ms=%.1f|sentKb=%d"
                  .formatted(
                      window.size(),
                      opened,
                      peak.getAndSet(0),
                      n,
                      upgrades.getAndSet(0),
                      nanos.getAndSet(0) / 1e6 / Math.max(1, n),
                      sent.getAndSet(0) / 1024);
          window.clear();
          return answer;
        });
  }
}
