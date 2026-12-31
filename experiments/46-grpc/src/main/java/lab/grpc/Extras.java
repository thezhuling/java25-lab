package lab.grpc;

import static lab.grpc.Calls.query;
import static lab.grpc.GrpcLab.outcome;
import static lab.grpc.GrpcLab.p;
import static lab.grpc.GrpcLab.title;

import io.grpc.health.v1.HealthCheckRequest;
import io.grpc.health.v1.HealthGrpc;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import lab.alpha.v1.SearchReply;
import org.springframework.util.ClassUtils;

/** The optional part: retries, threads, health, and the size of both encodings. */
class Extras {
  static void run() throws Exception {
    title("10 retries, counted on the server");
    try (var server = Apps.server(null)) {
      retry(server, "no policy     ", "UNA");
      retry(server, "max-attempts 4 ", "UNA", policy(4));
      retry(server, "max-attempts 10", "UNA", policy(10));
      retry(server, "max-attempts 4 ", "LIM", policy(4));

      title("11 health");
      try (var client = Apps.client(server.port())) {
        var health = HealthGrpc.newBlockingStub(client.channel());
        for (var name : List.of("", "lab.alpha.v1.AlphaSupplier"))
          p(
              "info",
              "service \"%s\": %s"
                  .formatted(
                      name,
                      outcome(() ->
                          health
                              .check(HealthCheckRequest.newBuilder().setService(name).build())
                              .getStatus())));
        p(
            "info",
            "spring-boot-health on the classpath: "
                + ClassUtils.isPresent(
                    "org.springframework.boot.health.contributor.HealthIndicator", null)
                + ", so SERVING says that the server is up, not that the application is well");
      }
    }
    title("12 the thread of a server method");
    thread("default                         ", null);
    thread("spring.threads.virtual.enabled  ", null, "spring.threads.virtual.enabled=true");
    thread("GrpcServerExecutorProvider bean ", Apps.VirtualThreads.class);
    title("13 size of the same offers");
    sizes();
  }

  private static String[] policy(int attempts) {
    var method = "spring.grpc.client.channel.alpha.service-config.method[0].";
    return new String[] {
      method + "name[0].service=lab.alpha.v1.AlphaSupplier",
      method + "retry.max-attempts=" + attempts,
      method + "retry.initial-backoff=10ms",
      method + "retry.max-backoff=50ms",
      method + "retry.backoff-multiplier=2",
      method + "retry.retryable-status-codes=UNAVAILABLE"
    };
  }

  private static void retry(Apps.Server server, String label, String from, String... properties) {
    try (var client = Apps.client(server.port(), properties)) {
      int before = server.service().calls.get();
      var result = outcome(() -> client.stub().search(query(from))).replaceAll(", after.*", "");
      p(
          "P8",
          "%s, %s: %d calls on the server, client: %s"
              .formatted(label, from, server.service().calls.get() - before, result));
    }
  }

  private static void thread(String label, Class<?> extra, String... properties) {
    try (var server = Apps.server(extra, properties);
        var client = Apps.client(server.port())) {
      client.stub().search(query("HKG"));
      p("info", label + server.service().thread);
    }
  }

  private static void sizes() throws Exception {
    try (var http = new MockHttp()) {
      for (int queries : List.of(1, 100)) {
        var reply = SearchReply.newBuilder();
        var json = new ArrayList<String>();
        for (int i = 0; i < queries; i++) {
          var q =
              query("HKG").toBuilder().setDate("2027-%02d-%02d".formatted(1 + i / 28, 1 + i % 28));
          reply.addAllOffers(AlphaService.offers(q.build()));
          var body =
              new String(
                  http.get("/alpha/search?from=HKG&to=TPE&date=" + q.getDate()),
                  StandardCharsets.UTF_8);
          json.add(body.substring(body.indexOf('[') + 1, body.lastIndexOf(']')));
        }
        byte[] text =
            ("{\"offers\":[" + String.join(",", json) + "]}").getBytes(StandardCharsets.UTF_8);
        byte[] binary = reply.build().toByteArray();
        int smallText = gzip(text);
        int smallBinary = gzip(binary);
        p(
            "P9",
            "%3d offers: Protobuf %d, JSON %d bytes (%d%%); gzip: Protobuf %d (%d%% of itself), JSON %d (%d%% of itself), Protobuf / JSON %d%%"
                .formatted(
                    queries * 2,
                    binary.length,
                    text.length,
                    percent(binary.length, text.length),
                    smallBinary,
                    percent(smallBinary, binary.length),
                    smallText,
                    percent(smallText, text.length),
                    percent(smallBinary, smallText)));
      }
    }
  }

  private static long percent(int part, int whole) {
    return Math.round(100.0 * part / whole);
  }

  private static int gzip(byte[] bytes) throws IOException {
    var out = new ByteArrayOutputStream();
    try (var zip = new GZIPOutputStream(out)) {
      zip.write(bytes);
    }
    return out.size();
  }

  private Extras() {}
}
