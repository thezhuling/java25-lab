package lab.grpc;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.rpc.ErrorInfo;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import lab.alpha.v1.AlphaSupplierGrpc;
import lab.alpha.v1.Offer;
import lab.alpha.v1.SearchReply;
import lab.alpha.v1.SearchRequest;

/// The alpha supplier over gRPC. The flights are the ones of `mock-supplier/MockSupplier.java`.
///
/// Origin codes that trigger something else:
///
/// - `NIL`: no offers
/// - `LIM`, `LI2`: refused, with the marker; the second one has a misleading description
/// - `QUO`, `OTH`: `RESOURCE_EXHAUSTED` without the marker, and with another reason
/// - `MRK`: the marker on another status code
/// - `THR`: like `LIM`, but thrown instead of passed to `onError`
/// - `ERR`: the method throws
/// - `UNA`: `UNAVAILABLE`
/// - `BIG`: more than 4 MB
/// - `EMP`: the first baggage is missing, the second is an empty string
/// - `SLP`, `POL`, `CTX`, `HND`, `ASY`: 3 s of work, see [Work]
class AlphaService extends AlphaSupplierGrpc.AlphaSupplierImplBase {
  static final String DOMAIN = "alpha.example";
  static final String RATE_LIMITED = "RATE_LIMITED";

  final AtomicInteger calls = new AtomicInteger();
  final AtomicInteger sent = new AtomicInteger();
  volatile String thread;
  volatile boolean sawDeadline;
  volatile CompletableFuture<Integer> watchEnded = new CompletableFuture<>();
  volatile CompletableFuture<Work> work = new CompletableFuture<>();

  @Override
  public void search(SearchRequest q, StreamObserver<SearchReply> out) {
    calls.incrementAndGet();
    thread = Thread.currentThread().toString();
    sawDeadline = Context.current().getDeadline() != null;
    switch (q.getFrom()) {
      case "LIM" -> out.onError(refusal(Status.Code.RESOURCE_EXHAUSTED, "busy", RATE_LIMITED));
      case "LI2" ->
          out.onError(
              refusal(
                  Status.Code.RESOURCE_EXHAUSTED,
                  "gRPC message exceeds maximum size 4194304: 5242885",
                  RATE_LIMITED));
      case "QUO" ->
          out.onError(
              Status.RESOURCE_EXHAUSTED
                  .withDescription("rate limited, too many requests")
                  .asRuntimeException());
      case "OTH" ->
          out.onError(refusal(Status.Code.RESOURCE_EXHAUSTED, "rate limited", "DISK_FULL"));
      case "MRK" -> out.onError(refusal(Status.Code.INTERNAL, "rate limited", RATE_LIMITED));
      case "THR" -> throw refusal(Status.Code.RESOURCE_EXHAUSTED, "busy", RATE_LIMITED);
      case "ERR" -> throw new IllegalStateException("secret detail");
      case "UNA" ->
          out.onError(Status.UNAVAILABLE.withDescription("try later").asRuntimeException());
      case "BIG" ->
          answer(
              out, SearchReply.newBuilder().setPad(ByteString.copyFrom(new byte[5 << 20])).build());
      case "SLP", "POL", "CTX", "HND", "ASY" ->
          new Work(q.getFrom(), (ServerCallStreamObserver<SearchReply>) out, work).start();
      default -> answer(out, SearchReply.newBuilder().addAllOffers(offers(q)).build());
    }
  }

  /** One offer every 100 ms: three of them, or no end at all for `LNG`. */
  @Override
  public void watch(SearchRequest q, StreamObserver<Offer> out) {
    var call = (ServerCallStreamObserver<Offer>) out;
    int count = q.getFrom().equals("LNG") ? 1000 : 3;
    var one = offers(q).getFirst();
    sent.set(0);
    try {
      for (int i = 0; i < count && !call.isCancelled(); i++) {
        call.onNext(one.toBuilder().setStops(i).build());
        sent.incrementAndGet();
        Thread.sleep(100);
      }
      if (!call.isCancelled()) call.onCompleted();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      watchEnded.complete(sent.get());
    }
  }

  static <T> void answer(StreamObserver<T> out, T reply) {
    out.onNext(reply);
    out.onCompleted();
  }

  /** The reason travels in the trailers, not in the description. */
  static StatusRuntimeException refusal(Status.Code code, String description, String reason) {
    return StatusProto.toStatusRuntimeException(
        com.google.rpc.Status.newBuilder()
            .setCode(code.value())
            .setMessage(description)
            .addDetails(
                Any.pack(ErrorInfo.newBuilder().setReason(reason).setDomain(DOMAIN).build()))
            .build());
  }

  /** The formula of MockSupplier.flights, for alpha only. */
  static List<Offer> offers(SearchRequest q) {
    if (q.getFrom().equals("NIL")) return List.of();
    int seed = 0;
    for (char c : ("alpha" + q.getFrom() + q.getTo() + q.getDate()).toCharArray())
      seed = (seed * 31 + c) & 0xFFFFFF;
    int cents = 80_000 + seed % 90_000;
    int no = 100 + seed % 800;
    var first = offer(q, "XA" + no, "ECONOMY", cents, "08:30").build();
    var second = offer(q, "XA" + (no + 1), "BUSINESS", cents * 3L, "19:05");
    return List.of(first, second.setBaggage(q.getFrom().equals("EMP") ? "" : "2 x 23KG").build());
  }

  private static Offer.Builder offer(
      SearchRequest q, String no, String cabin, long cents, String time) {
    return Offer.newBuilder()
        .setFlightNo(no)
        .setCarrier("示例航空")
        .setCabin(cabin)
        .setPriceCents(cents)
        .setCurrency("CNY")
        .setDepartAt(q.getDate() + "T" + time + ":00")
        .setValidUntil(q.getDate() + "T00:00:00+08:00");
  }
}
