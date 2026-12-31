package lab.grpc;

import io.grpc.StatusRuntimeException;
import java.util.List;
import java.util.concurrent.Callable;

/// Lesson 46: the alpha supplier over gRPC, what both sides see when a call fails, and which
/// changes of a message an old caller survives.
///
/// ```
/// bin/lesson 46-grpc          the experiments
/// bin/lesson 46-grpc check    the exercise in lab.grpc.exercise
/// ```
public class GrpcLab {
  public static void main(String[] args) throws Exception {
    int exit = 0;
    if (List.of(args).contains("check")) {
      exit = ExerciseCheck.run() ? 0 : 1;
    } else {
      System.out.println(
          "Java %s, Spring Boot %s, grpc-java %s"
              .formatted(
                  Runtime.version(),
                  org.springframework.boot.SpringBootVersion.getVersion(),
                  io.grpc.internal.GrpcUtil.getGrpcBuildVersion().getImplementationVersion()));
      Calls.run();
      Evolution.run();
      Extras.run();
    }
    System.exit(exit);
  }

  static void title(String text) {
    System.out.println("\n-- " + text);
  }

  static void p(String prediction, String text) {
    System.out.printf("%-5s %s%n", prediction, text);
  }

  static long ms(long since) {
    return (System.nanoTime() - since) / 1_000_000;
  }

  /** The value or the status of a call, and how long the caller waited. */
  static String outcome(Callable<?> call) {
    long start = System.nanoTime();
    String result;
    try {
      result = String.valueOf(call.call());
    } catch (StatusRuntimeException e) {
      result = status(e);
    } catch (Exception e) {
      result = e.toString();
    }
    return result + ", after " + ms(start) + " ms";
  }

  static String status(StatusRuntimeException e) {
    var description = e.getStatus().getDescription();
    // The rest of a deadline description is addresses.
    return e.getStatus().getCode()
        + (description == null ? ", no description" : " \"" + description.split("\\. ")[0] + "\"");
  }
}
