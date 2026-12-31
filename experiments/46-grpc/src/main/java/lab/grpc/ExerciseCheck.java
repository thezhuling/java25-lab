package lab.grpc;

import static lab.grpc.GrpcLab.ms;

import com.google.protobuf.ByteString;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor.Type;
import com.google.protobuf.DynamicMessage;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import lab.grpc.exercise.GrpcAlphaClient;
import lab.grpc.model.Offer;
import lab.grpc.model.SupplierResult;

/// `bin/lesson 46-grpc check`: checks `alpha.proto` and `GrpcAlphaClient` of the exercise. The
/// supplier always speaks the published version, so after step 3 every call is a new client and an
/// old server.
class ExerciseCheck {
  private static final Duration DEADLINE = Duration.ofMillis(400);
  private static final int STOPS = 6;
  private static final int BAGGAGE = 7;

  private int failed;

  static boolean run() throws Exception {
    var check = new ExerciseCheck();
    System.out.println("-- step 1 the messages");
    var offer = check.messages();
    System.out.println("-- step 2 the client");
    check.client();
    System.out.println("-- step 3 the next version");
    if (offer == null || offer.getFields().isEmpty()) check.fail("no Offer to look at yet");
    else check.nextVersion(offer);
    System.out.println(
        check.failed == 0 ? "EXERCISE PASSED" : "NOT YET: " + check.failed + " FAIL");
    return check.failed == 0;
  }

  private void fail(String text) {
    failed++;
    System.out.println("FAIL " + text);
  }

  private void check(boolean ok, String what, Object seen) {
    if (ok) System.out.println("PASS " + what);
    else fail(what + ", but: " + seen);
  }

  // Step 1. By reflection, so that this class compiles whatever the proto looks like.

  private Descriptor messages() {
    var request = compare("SearchRequest", lab.alpha.v1.SearchRequest.getDescriptor(), -1);
    var reply = compare("SearchReply", lab.alpha.v1.SearchReply.getDescriptor(), 15);
    var offer = compare("Offer", lab.alpha.v1.Offer.getDescriptor(), STOPS);
    return request == null || reply == null ? null : offer;
  }

  /** Every published field is there with its number, name and type; {@code free} may be missing. */
  private Descriptor compare(String name, Descriptor published, int free) {
    Descriptor mine;
    try {
      mine =
          (Descriptor)
              Class.forName("lab.grpc.exercise.v1." + name).getMethod("getDescriptor").invoke(null);
    } catch (ReflectiveOperationException e) {
      fail("message " + name + " not found in the package lab.grpc.exercise.v1");
      return null;
    }
    int before = failed;
    for (var field : published.getFields()) {
      if (field.getNumber() == free) continue;
      var own = mine.findFieldByNumber(field.getNumber());
      var label = name + " " + field.getNumber() + " " + field.getName();
      if (own == null) fail(label + " is missing");
      else if (!own.getName().equals(field.getName())) fail(label + " is called " + own.getName());
      else if (own.getType() != field.getType() || own.isRepeated() != field.isRepeated())
        fail(label + " has another type than published");
      else if (own.hasPresence() != field.hasPresence())
        fail(
            label
                + (field.hasPresence()
                    ? ": missing and empty look the same"
                    : " is optional, the published one is not"));
    }
    if (failed == before) System.out.println("PASS " + name + " fits what the supplier published");
    return mine;
  }

  // Step 2.

  private void client() throws Exception {
    try (var server = Apps.server(null);
        var app = Apps.client(server.port());
        var mock = new MockHttp()) {
      var http = new HttpAlpha(mock.url, Duration.ofSeconds(5));
      var channel = app.channel();
      // Connections and classes first, on a client that is not checked.
      app.stub().search(Calls.query("HKG"));
      var warm = search(new GrpcAlphaClient(channel, Duration.ofSeconds(10)), "HKG", "TPE");
      if (warm instanceof Throwable t && root(t) instanceof UnsupportedOperationException) {
        fail("GrpcAlphaClient.search is not written yet");
        return;
      }
      var client = new GrpcAlphaClient(channel, DEADLINE);
      // CAN has a price of 1197.20: equals sees the difference to 1197.2.
      for (var q : List.of("HKG TPE", "PEK NRT", "CAN TPE", "NIL TPE", "LIM TPE")) {
        var from = q.substring(0, 3);
        var to = q.substring(4);
        var expected = http.search(from, to, "2027-03-01");
        var seen = search(client, from, to);
        check(
            expected.equals(seen), q + ": the same result as over HTTP", seen + " and " + expected);
      }
      var sawDeadline = server.service().sawDeadline;
      check(sawDeadline, "the supplier was told the deadline", "the call had none");
      var empty = search(client, "EMP", "TPE");
      check(
          empty instanceof SupplierResult.Priced(var _, var offers)
              && offers.size() == 2
              && offers.get(0).baggage() == null
              && "".equals(offers.get(1).baggage()),
          "a missing baggage is null and an empty one is empty",
          empty instanceof SupplierResult.Priced r
              ? r.offers().stream().map(Offer::baggage).toList()
              : empty);

      expect(client, "LI2", new SupplierResult.RateLimited("alpha"), "marker, misleading text");
      expectFailed(
          client, "QUO", "RESOURCE_EXHAUSTED without a marker, the text says rate limited");
      expectFailed(client, "OTH", "RESOURCE_EXHAUSTED with another reason");
      expectFailed(client, "MRK", "the marker on another status code");
      expectFailed(client, "BIG", "more than 4 MB");
      expectFailed(client, "ERR", "the supplier threw");
      expectFailed(client, "UNA", "UNAVAILABLE");

      long start = System.nanoTime();
      var slow = search(client, "SLP", "TPE");
      long took = ms(start);
      check(slow.equals(new SupplierResult.Timeout("alpha")), "a slow supplier is a Timeout", slow);
      check(
          took >= DEADLINE.toMillis() - 20 && took <= DEADLINE.toMillis() + 200,
          "it came back within the deadline of 400 ms and 200 ms more",
          took + " ms");
      // Longer than the deadline after the client was made: a deadline kept in a field is over by
      // now.
      Thread.sleep(DEADLINE.toMillis() + 100);
      var later = search(client, "HKG", "TPE");
      check(
          later instanceof SupplierResult.Priced, "the same client still works afterwards", later);
    }
  }

  private void expect(GrpcAlphaClient client, String from, SupplierResult expected, String what) {
    var seen = search(client, from, "TPE");
    check(expected.equals(seen), what + ": " + expected.getClass().getSimpleName(), seen);
  }

  private void expectFailed(GrpcAlphaClient client, String from, String what) {
    var seen = search(client, from, "TPE");
    check(seen instanceof SupplierResult.Failed, what + ": Failed", seen);
  }

  /** The result, or what was thrown. */
  private static Object search(GrpcAlphaClient client, String from, String to) {
    Callable<SupplierResult> call = () -> client.search(from, to, "2027-03-01");
    try {
      return Objects.requireNonNullElse(call.call(), "null");
    } catch (Exception e) {
      return e;
    }
  }

  private static Throwable root(Throwable t) {
    while (t.getCause() != null) t = t.getCause();
    return t;
  }

  // Step 3.

  private void nextVersion(Descriptor mine) throws Exception {
    var published = lab.alpha.v1.Offer.getDescriptor();
    var seats = mine.findFieldByName("seats_left");
    boolean fits =
        seats != null
            && List.of(Type.INT32, Type.UINT32, Type.SINT32).contains(seats.getType())
            && !seats.isRepeated();
    check(
        fits,
        "seats_left is there, a small whole number",
        seats == null ? "missing" : seats.getType());
    if (seats != null) {
      check(
          published.findFieldByNumber(seats.getNumber()) == null,
          "seats_left has a number that was never used",
          "number " + seats.getNumber());
      check(seats.hasPresence(), "seats_left can be told apart from 0", "a missing one reads as 0");
    }
    check(mine.findFieldByName("stops") == null, "stops is gone", "it is still there");
    check(
        mine.isReservedNumber(STOPS),
        "the number of stops is reserved",
        "somebody may use it again");
    if (!mine.isReservedName("stops"))
      System.out.println("NOTE the name stops is not reserved, that matters for JSON");
    if (!fits) return;

    // Old bytes to the new message.
    var old =
        lab.alpha.v1.Offer.newBuilder()
            .setFlightNo("XA100")
            .setPriceCents(5_000_000_000L)
            .setStops(1)
            .setBaggage("")
            .build();
    var asNew = DynamicMessage.parseFrom(mine, old.toByteArray());
    check(
        "XA100".equals(value(asNew, 1))
            && Long.valueOf(5_000_000_000L).equals(value(asNew, 4))
            && has(asNew, BAGGAGE)
            && !asNew.hasField(seats)
            && Integer.valueOf(0).equals(asNew.getField(seats)),
        "the new version reads the old bytes, and stops does not turn into seats",
        asNew.toString().replace('\n', ' '));
    // New bytes to the old message, which hands them on.
    var fresh =
        DynamicMessage.newBuilder(mine)
            .setField(seats, 9)
            .setUnknownFields(com.google.protobuf.UnknownFieldSet.getDefaultInstance());
    set(fresh, mine.findFieldByNumber(1), "XA200");
    set(fresh, mine.findFieldByNumber(4), 5_000_000_000L);
    ByteString bytes = fresh.build().toByteString();
    var asOld = lab.alpha.v1.Offer.parseFrom(bytes);
    var back = DynamicMessage.parseFrom(mine, asOld.toByteString());
    check(
        asOld.getFlightNo().equals("XA200")
            && asOld.getPriceCents() == 5_000_000_000L
            && asOld.getStops() == 0
            && back.getField(seats).equals(9),
        "the old version reads the new bytes and keeps seats_left when it hands them on",
        asOld.toString().replace('\n', ' '));
  }

  private static Object value(DynamicMessage message, int number) {
    var field = message.getDescriptorForType().findFieldByNumber(number);
    return field == null ? null : message.getField(field);
  }

  private static boolean has(DynamicMessage message, int number) {
    var field = message.getDescriptorForType().findFieldByNumber(number);
    return field != null && field.hasPresence() && message.hasField(field);
  }

  private static void set(DynamicMessage.Builder to, FieldDescriptor field, Object value) {
    boolean fits =
        field != null
            && !field.isRepeated()
            && field.getJavaType()
                == (value instanceof String
                    ? FieldDescriptor.JavaType.STRING
                    : FieldDescriptor.JavaType.LONG);
    if (fits) to.setField(field, value);
  }
}
