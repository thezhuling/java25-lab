package lab.grpc;

import static lab.grpc.GrpcLab.ms;
import static lab.grpc.GrpcLab.outcome;
import static lab.grpc.GrpcLab.p;
import static lab.grpc.GrpcLab.status;
import static lab.grpc.GrpcLab.title;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.rpc.ErrorInfo;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.StatusProto;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lab.alpha.v1.AlphaSupplierGrpc;
import lab.alpha.v1.AlphaSupplierGrpc.AlphaSupplierBlockingStub;
import lab.alpha.v1.SearchRequest;
import lab.grpc.model.Offer;
import org.slf4j.LoggerFactory;

/** Experiment 1: success, timeout and errors, seen from both sides. */
class Calls {
  static final String EXCEPTIONS = "org.springframework.grpc.server.exception";

  static void run() throws Exception {
    try (var server = Apps.server(null);
        var client = Apps.client(server.port())) {
      var service = server.service();
      var stub = client.stub();
      title("1 the same offers as over HTTP");
      try (var http = new MockHttp()) {
        compare(stub, http);
      }
      title("2 server stream, one offer every 100 ms");
      var arrivals = new ArrayList<String>();
      long start = System.nanoTime();
      stub.watch(query("HKG"))
          .forEachRemaining(o -> arrivals.add("#" + o.getStops() + " at " + ms(start) + " ms"));
      p("P2", arrivals + ", end after " + ms(start) + " ms");

      title("3 deadline 500 ms, the server needs 3 s");
      deadline(stub, service);
      title("4 status codes");
      codes(stub, server);
      title("5 a deadline for the whole channel, and one stored in a field");
      channelDeadline(server);
      storedDeadline(stub, service);
    }
    title("6 what an unhandled exception leaves behind on the server");
    unhandled();
  }

  static SearchRequest query(String from) {
    return SearchRequest.newBuilder().setFrom(from).setTo("TPE").setDate("2027-03-01").build();
  }

  private static void compare(AlphaSupplierBlockingStub stub, MockHttp mock) {
    var http = new HttpAlpha(mock.url, Duration.ofSeconds(2));
    for (var q :
        List.of(
            query("HKG"),
            query("PEK").toBuilder().setDate("2027-12-31").build(),
            query("CAN"),
            query("NIL"))) {
      var overGrpc = stub.search(q).getOffersList().stream().map(Calls::toOffer).toList();
      var overHttp =
          switch (http.search(q.getFrom(), q.getTo(), q.getDate())) {
            case lab.grpc.model.SupplierResult.Priced r -> r.offers();
            case lab.grpc.model.SupplierResult.NoOffers _ -> List.<Offer>of();
            case lab.grpc.model.SupplierResult other ->
                throw new IllegalStateException(other.toString());
          };
      p(
          "P1",
          "%s-%s %s: equal=%s, prices %s, baggage %s"
              .formatted(
                  q.getFrom(),
                  q.getTo(),
                  q.getDate(),
                  overGrpc.equals(overHttp),
                  overGrpc.stream().map(Offer::price).toList(),
                  overGrpc.stream().map(Offer::baggage).toList()));
      if (!overGrpc.equals(overHttp)) p("P1", "  gRPC " + overGrpc + "\n        HTTP " + overHttp);
    }
    p(
        "P1",
        "LIM: gRPC %s, HTTP %s"
            .formatted(
                outcome(() -> stub.search(query("LIM"))).split(" ")[0],
                http.search("LIM", "TPE", "2027-03-01")));
  }

  static Offer toOffer(lab.alpha.v1.Offer o) {
    return new Offer(
        "alpha",
        o.getFlightNo(),
        o.getCarrier(),
        o.getCabin(),
        BigDecimal.valueOf(o.getPriceCents(), 2),
        o.getCurrency(),
        o.hasBaggage() ? o.getBaggage() : null,
        LocalDateTime.parse(o.getDepartAt()),
        Date.from(OffsetDateTime.parse(o.getValidUntil()).toInstant()));
  }

  private static void deadline(AlphaSupplierBlockingStub stub, AlphaService service)
      throws Exception {
    for (var mode :
        List.of(
            "SLP no reaction         ",
            "POL polls isCancelled   ",
            "CTX Context listener    ",
            "HND setOnCancelHandler  ",
            "ASY same, own thread    ")) {
      var from = mode.substring(0, 3);
      service.work = new CompletableFuture<>();
      var result =
          outcome(() ->
              stub.withDeadlineAfter(500, TimeUnit.MILLISECONDS)
                  .search(query(from))
                  .getOffersCount());
      p(from.equals("SLP") ? "P2" : "P3", mode + "client: " + result);
      p("", " ".repeat(mode.length()) + "server: " + service.work.get(10, TimeUnit.SECONDS));
    }
  }

  private static void codes(AlphaSupplierBlockingStub stub, Apps.Server server) {
    for (var from : List.of("LIM", "BIG", "ERR")) {
      p("P2", from + " " + codeAndMarker(() -> stub.search(query(from))));
    }
    p(
        "info",
        "THR, LIM thrown instead of onError: " + codeAndMarker(() -> stub.search(query("THR"))));
    p("info", "QUO " + codeAndMarker(() -> stub.search(query("QUO"))));
    try (var large =
        Apps.client(
            server.port(), "spring.grpc.client.channel.alpha.inbound.message.max-size=8MB")) {
      p(
          "info",
          "BIG with max-size 8MB: "
              + outcome(() -> large.stub().search(query("BIG")).getSerializedSize() + " bytes"));
    }
  }

  private static String codeAndMarker(Callable<?> call) {
    try {
      return String.valueOf(call.call());
    } catch (StatusRuntimeException e) {
      return status(e) + ", marker: " + marker(e);
    } catch (Exception e) {
      return e.toString();
    }
  }

  static String marker(StatusRuntimeException e) {
    try {
      for (var detail : StatusProto.fromThrowable(e).getDetailsList())
        if (detail.is(ErrorInfo.class)) return detail.unpack(ErrorInfo.class).getReason();
      return "none";
    } catch (com.google.protobuf.InvalidProtocolBufferException bad) {
      return bad.toString();
    }
  }

  private static void channelDeadline(Apps.Server server) throws Exception {
    var service = server.service();
    service.watchEnded = new CompletableFuture<>();
    try (var client =
        Apps.client(server.port(), "spring.grpc.client.channel.alpha.default.deadline=700ms")) {
      long start = System.nanoTime();
      int received = 0;
      try {
        var offers = client.stub().watch(query("LNG"));
        while (offers.hasNext()) {
          offers.next();
          received++;
        }
      } catch (StatusRuntimeException e) {
        p(
            "P2",
            "endless stream, default.deadline=700ms: %d offers, then %s after %d ms, server stopped after %d"
                .formatted(
                    received,
                    e.getStatus().getCode(),
                    ms(start),
                    service.watchEnded.get(5, TimeUnit.SECONDS)));
      }
      Thread.sleep(100);
      p(
          "info",
          "next call on the same channel: "
              + outcome(() -> client.stub().search(query("HKG")).getOffersCount() + " offers"));
    }
  }

  private static void storedDeadline(AlphaSupplierBlockingStub stub, AlphaService service)
      throws Exception {
    var stored = stub.withDeadlineAfter(500, TimeUnit.MILLISECONDS);
    for (var when : List.of("at once  ", "600 ms on")) {
      int before = service.calls.get();
      var result = outcome(() -> stored.search(query("HKG")).getOffersCount() + " offers");
      Thread.sleep(600);
      p(
          "P5",
          "stub with a stored deadline, %s: %s, calls that reached the server: %d"
              .formatted(when, result, service.calls.get() - before));
    }
  }

  private static void unhandled() throws Exception {
    try (var server = Apps.server(null);
        var client = Apps.client(server.port())) {
      logged("Spring defaults        ", client.stub());
      var logger = (Logger) LoggerFactory.getLogger(EXCEPTIONS);
      logger.setLevel(Level.DEBUG);
      logged("the package on debug   ", client.stub());
      logger.setLevel(null);
      // The same service on grpc-java alone, while Boot still forwards java.util.logging.
      var plain =
          NettyServerBuilder.forAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
              .addService(new AlphaService())
              .build()
              .start();
      var channel =
          NettyChannelBuilder.forAddress("127.0.0.1", plain.getPort()).usePlaintext().build();
      logged("grpc-java without Spring", AlphaSupplierGrpc.newBlockingStub(channel));
      channel.shutdownNow();
      plain.shutdownNow();
    }
    try (var server = Apps.server(Apps.LogUnhandled.class);
        var client = Apps.client(server.port())) {
      logged("own handler, returns null", client.stub());
    }
    try (var server = Apps.server(Apps.LogAndAnswer.class);
        var client = Apps.client(server.port())) {
      logged("... answers INTERNAL     ", client.stub());
    }
  }

  private static void logged(String label, AlphaSupplierBlockingStub stub) throws Exception {
    var root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    stub.search(query("HKG"));
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    root.addAppender(appender);
    var result = outcome(() -> stub.search(query("ERR")));
    Thread.sleep(200);
    root.detachAppender(appender);
    var events = List.copyOf(appender.list);
    p("P4", label + " client: " + result.replaceAll(", after.*", ""));
    p(
        "",
        " ".repeat(label.length())
            + " server log at "
            + root.getLevel()
            + ": "
            + events.size()
            + " events");
    for (var e : events)
      p(
          "",
          "    %s %s: %s, exception %s"
              .formatted(
                  e.getLevel(),
                  e.getLoggerName(),
                  e.getFormattedMessage().lines().findFirst().orElse(""),
                  e.getThrowableProxy() == null ? "none" : e.getThrowableProxy().getMessage()));
  }

  private Calls() {}
}
