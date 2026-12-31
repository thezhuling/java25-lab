package lab.grpc;

import static lab.grpc.GrpcLab.p;
import static lab.grpc.GrpcLab.title;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import lab.evo.Cabin;
import lab.evo.Cabin2;
import lab.evo.EnumValueAdded;
import lab.evo.Fare;
import lab.evo.FieldAdded;
import lab.evo.FieldRemoved;
import lab.evo.NameChanged;
import lab.evo.NumberReused;
import lab.evo.TypeChanged;
import lab.evo.TypeNarrowed;

/** Experiment 2: one change at a time to a published message, bytes from one side to the other. */
class Evolution {
  static void run() throws Exception {
    var fare =
        Fare.newBuilder()
            .setFlightNo("XA100")
            .setPriceCents(5_000_000_000L)
            .setStops(1)
            .setCabin(Cabin.BUSINESS)
            .build();
    byte[] old = fare.toByteArray();

    title("7 one change to the message, bytes both ways");
    var added = FieldAdded.newBuilder().setFlightNo("XA100").setBaggage("23KG").build();
    var forwarded = Fare.parseFrom(added.toByteArray()).toByteArray();
    p(
        "P6",
        "field added:    new reads old: hasBaggage=%s; old reads new and forwards it: baggage=%s"
            .formatted(
                FieldAdded.parseFrom(old).hasBaggage(),
                FieldAdded.parseFrom(forwarded).getBaggage()));
    p("P6", "name changed:   new reads old: " + NameChanged.parseFrom(old).getFlightNumber());
    var removed = FieldRemoved.newBuilder().setFlightNo("XA100").build();
    p(
        "P6",
        "field removed:  old reads new: stops=" + Fare.parseFrom(removed.toByteArray()).getStops());
    p(
        "P6",
        "number reused:  stops=1 is read as seats_left="
            + NumberReused.parseFrom(old).getSeatsLeft());
    p("P6", "int64 to int32: 5000000000 is read as " + TypeNarrowed.parseFrom(old).getPriceCents());
    p("P6", "int64 to double: 5000000000 is read as " + TypeChanged.parseFrom(old).getPrice());
    var first = EnumValueAdded.newBuilder().setCabin(Cabin2.FIRST2).build();
    var unknown = Fare.parseFrom(first.toByteArray());
    p(
        "P6",
        "enum value added: old reads new: %s, number %d"
            .formatted(unknown.getCabin(), unknown.getCabinValue()));

    title("8 the same through JSON");
    var print = JsonFormat.printer().omittingInsignificantWhitespace();
    var renamed = print.print(NameChanged.parseFrom(old));
    p("P6", "old writes " + print.print(fare));
    p("P6", "name changed, new writes " + renamed);
    p("P6", "  old reads it: " + read(JsonFormat.parser(), renamed));
    p("P6", "  old reads it, ignoringUnknownFields: " + read(lenient(), renamed));
    p("info", "enum value added, old writes " + print.print(unknown));
    p(
        "info",
        "field removed, new reads old: " + readRemoved(JsonFormat.parser(), print.print(fare)));

    title("9 protoc and a reserved number");
    compile(
        "P7",
        "number 3 again, reserved    ",
        "reserved 3; reserved \"stops\";",
        "int32 seats_left = 3;");
    compile(
        "P7",
        "name stops again, reserved  ",
        "reserved 3; reserved \"stops\";",
        "string stops = 5;");
    compile("P7", "number 3 again, not reserved", "", "int32 seats_left = 3;");
  }

  private static JsonFormat.Parser lenient() {
    return JsonFormat.parser().ignoringUnknownFields();
  }

  private static String read(JsonFormat.Parser parser, String json) {
    var fare = Fare.newBuilder();
    try {
      parser.merge(json, fare);
      return "flight_no=\"%s\", price_cents=%d".formatted(fare.getFlightNo(), fare.getPriceCents());
    } catch (InvalidProtocolBufferException e) {
      return "error, " + e.getMessage();
    }
  }

  private static String readRemoved(JsonFormat.Parser parser, String json) {
    var fare = FieldRemoved.newBuilder();
    try {
      parser.merge(json, fare);
      return "flight_no=\"%s\"".formatted(fare.getFlightNo());
    } catch (InvalidProtocolBufferException e) {
      return "error, " + e.getMessage();
    }
  }

  private static void compile(String prediction, String label, String reserved, String field)
      throws Exception {
    var dir = Files.createTempDirectory("lesson-46-");
    var proto = dir.resolve("fare.proto");
    var descriptor = dir.resolve("fare.bin");
    var protoc = dir.resolve("protoc");
    try {
      // A copy, because the downloaded file is not executable.
      Files.copy(protoc(), protoc);
      protoc.toFile().setExecutable(true);
      Files.writeString(
          proto,
          """
          syntax = "proto3";
          message Fare {
            %s
            string flight_no = 1;
            int64 price_cents = 2;
            %s
          }
          """
              .formatted(reserved, field));
      var process =
          new ProcessBuilder(
                  protoc.toString(),
                  "-I" + dir,
                  "--descriptor_set_out=" + descriptor,
                  proto.toString())
              .redirectErrorStream(true)
              .start();
      var text = new String(process.getInputStream().readAllBytes()).replace(dir + "/", "").strip();
      p(
          prediction,
          "%s: exit code %d, %s"
              .formatted(label, process.waitFor(), text.isEmpty() ? "no message" : "messages:"));
      text.lines().forEach(line -> p("", "    " + line));
    } finally {
      Files.deleteIfExists(descriptor);
      Files.deleteIfExists(proto);
      Files.deleteIfExists(protoc);
      Files.delete(dir);
    }
  }

  /** The program that the build downloaded, not one that happens to be on the PATH. */
  private static Path protoc() throws IOException {
    var settings = new Properties();
    try (var in = Evolution.class.getResourceAsStream("/application.properties")) {
      settings.load(in);
    }
    var dir = Path.of(settings.getProperty("lab.protoc-dir"));
    try (var files = Files.newDirectoryStream(dir, "protoc-*.exe")) {
      for (var file : files) return file;
    }
    throw new IOException("no protoc in " + dir);
  }

  private Evolution() {}
}
