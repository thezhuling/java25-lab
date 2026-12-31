package lab.webflux;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/// WebFlux or MVC with virtual threads.
///
/// ```
/// bin/lesson 45-webflux                      everything, about 90 s
/// bin/lesson 45-webflux stream block         only these parts, of: stream block extras heap
/// bin/lock bin/lesson 45-webflux heap        the only part that needs the computer for itself
/// LAB_SMALL=1 bin/lesson 45-webflux          200 requests in the heap part, one round
/// LAB_SMALL=2000 bin/lesson 45-webflux heap  the full 2000, still one round
/// ```
///
/// For the exercise:
///
/// ```
/// bin/build experiments/45-webflux/exercise
/// bin/lesson 45-webflux check                checks it
/// bin/lesson 45-webflux serve                runs it with suppliers, to try it with curl
/// ```
///
/// Both take the path of another jar as a second argument.
public class Main {
  static final String VIRTUAL = "--spring.threads.virtual.enabled=";
  static final String TYPE = "--spring.main.web-application-type=";

  public static void main(String[] args) throws Exception {
    var rest = args.length < 2 ? new String[0] : Arrays.copyOfRange(args, 1, args.length);
    switch (args.length == 0 ? "" : args[0]) {
      case "child" -> App.run(rest);
      case "extras-child" -> Extras.child(rest);
      case "check", "serve" -> {
        var jar =
            rest.length > 0
                ? Path.of(rest[0])
                : Path.of(Proc.classPath()).resolve("../../exercise/target/exercise.jar");
        if (args[0].equals("serve")) ExerciseCheck.serve(jar.normalize());
        else ExerciseCheck.run(jar.normalize());
      }
      default -> {
        var parts = args.length == 0 ? List.of("stream", "block", "extras", "heap") : List.of(args);
        long t = System.nanoTime();
        try (var upstream = new Upstream()) {
          for (var part : parts)
            switch (part) {
              case "stream" -> Streams.run(upstream);
              case "block" -> Blocking.run(upstream);
              case "extras" -> Extras.run(upstream);
              case "heap" -> Heap.run(upstream);
              default -> throw new IllegalArgumentException(part);
            }
        }
        System.out.printf("%ndone in %d s%n", (System.nanoTime() - t) / 1_000_000_000);
        System.exit(0);
      }
    }
  }

  /** Runs untimed things side by side, and prints what they return in this order. */
  @SafeVarargs
  static void together(Callable<String>... tasks) throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Future<String> f : executor.invokeAll(List.of(tasks))) System.out.println(f.get());
    }
  }

  static void title(String text) {
    System.out.println("\n== " + text);
  }
}
