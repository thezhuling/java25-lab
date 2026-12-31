package lab.upgrade;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordingFile;

/** Experiment 2, first part: who writes final fields, and which tool tells. */
class FinalFields {
  static final String OPTION = "--illegal-final-field-mutation=";

  static void run() throws Exception {
    Main.title("experiment 2: writing a final field by reflection");
    one("25           ", Child.OLD, List.of());
    one("27           ", Child.NEW, List.of());
    one("27 deny      ", Child.NEW, List.of(OPTION + "deny"));
    var refused = Child.main(Child.OLD, List.of(OPTION + "deny"), FinalFieldChild.class, "own");
    System.out.println(
        "P6 25 with the option of 27: exit code " + refused.exit() + ", " + refused.lines().get(0));

    Main.title("three JSON libraries in one JVM, reading into the same class with a final field");
    json("25", "json");
    for (var mode : List.of("warn", "debug", "deny")) json(mode, "json");
    Main.title("the same, but Gson reads into a class of its own");
    json("warn", "json-apart");
  }

  private static void json(String mode, String work) throws Exception {
    boolean old = mode.equals("25");
    System.out.println(old ? "on 25" : "on 27, " + OPTION + mode);
    var recording = Files.createTempFile("lab-44", ".jfr");
    try {
      var jvm = new ArrayList<>(List.of("-XX:StartFlightRecording:filename=" + recording));
      if (!old) jvm.add(OPTION + mode);
      var result = Child.main(old ? Child.OLD : Child.NEW, jvm, FinalFieldChild.class, work);
      result.answers().forEach(l -> System.out.println("P8   " + l));
      // "debug" prints the sentence without WARNING in front
      var warnings =
          result.lines().stream().filter(l -> l.matches("(WARNING: )?Final field .*")).toList();
      System.out.println("P6   warnings: " + warnings.size());
      warnings.forEach(l -> System.out.println("P6     " + withoutPath(l)));
      if (!old) print("P7", recording);
    } finally {
      Files.delete(recording);
    }
  }

  private static void one(String name, Path jdk, List<String> jvm) throws Exception {
    var result = Child.main(jdk, jvm, FinalFieldChild.class, "own");
    System.out.println("P6 " + name + " " + result.answers());
    result.containing("WARNING").forEach(l -> System.out.println("P6     " + withoutPath(l)));
  }

  static void print(String id, Path recording) throws IOException {
    var events = events(recording);
    System.out.println(
        id
            + "   jdk.FinalFieldMutation events: "
            + events.values().stream().mapToInt(i -> i).sum());
    events.forEach((what, count) -> System.out.println(id + "     " + count + " x " + what));
  }

  /** Field and the first frame outside java.base, with the number of events. */
  static TreeMap<String, Integer> events(Path recording) throws IOException {
    var found = new TreeMap<String, Integer>();
    var all = RecordingFile.readAllEvents(recording);
    if (all.isEmpty()) throw new IOException("nothing recorded, so no events proves nothing");
    for (var event : all) {
      if (!event.getEventType().getName().equals("jdk.FinalFieldMutation")) continue;
      var by = "unknown";
      if (event.getStackTrace() != null)
        for (var frame : event.getStackTrace().getFrames()) {
          var type = frame.getMethod().getType().getName();
          if (type.startsWith("java.") || type.startsWith("jdk.")) continue;
          by = type + "." + frame.getMethod().getName();
          break;
        }
      RecordedClass declaring = event.getValue("declaringClass");
      found.merge(
          declaring.getName() + "." + event.getString("fieldName") + " by " + by, 1, Integer::sum);
    }
    return found;
  }

  static String withoutPath(String line) {
    return line.replaceAll("file:\\S*/", "");
  }
}
