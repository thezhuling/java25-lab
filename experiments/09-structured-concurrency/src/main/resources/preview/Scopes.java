package lab.structured;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.FailedException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.regex.Pattern;

/** Everything that needs --enable-preview. Preview compiles this file at run time. */
class Scopes {
  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "core" -> core();
      case "timeout" -> timeout();
      case "stubborn" -> stubborn();
      case "policies" -> policies();
      case "misuse" -> misuse();
      case "dump" -> dump();
    }
  }

  /** The whole of it: no cancel, no order to think about. */
  static List<String> all(List<Callable<String>> calls) throws InterruptedException {
    try (var scope = StructuredTaskScope.open(Joiner.<String>allSuccessfulOrThrow())) {
      calls.forEach(scope::fork);
      return scope.join().map(Subtask::get).toList();
    }
  }

  static void core() throws Exception {
    Search.failingFirst().report("P4 scope, failing one first", Scopes::all);
    Search.failingLast().report("P4 scope, failing one last", Scopes::all);
    for (int i = 0; i < 3; i++) {
      var s = Search.failingFirst();
      s.report("P4 the moment join() throws, try " + (i + 1), c -> marked(s, c, null));
    }
  }

  static Object marked(Search search, List<Callable<String>> calls, Duration timeout)
      throws InterruptedException {
    try (var scope =
        StructuredTaskScope.open(
            Joiner.<String>awaitAllSuccessfulOrThrow(),
            cf -> timeout == null ? cf : cf.withTimeout(timeout))) {
      calls.forEach(scope::fork);
      try {
        return scope.join();
      } catch (FailedException | StructuredTaskScope.TimeoutException e) {
        search.mark("join throws");
        throw e;
      }
    }
  }

  static void timeout() throws Exception {
    StructuredConcurrency.slow()
        .report(
            "P5 scope, withTimeout(300 ms)",
            c -> {
              try (var scope =
                  StructuredTaskScope.open(
                      Joiner.<String>awaitAll(), cf -> cf.withTimeout(Duration.ofMillis(300)))) {
                var subtasks = new ArrayList<Subtask<String>>();
                for (var call : c) subtasks.add(scope.fork(call));
                try {
                  return scope.join();
                } finally {
                  System.out.println(
                      "P5 after the timeout: " + subtasks.stream().map(Subtask::state).toList());
                  show("P5 get() of the one that was ready in time", subtasks.getFirst()::get);
                }
              }
            });
  }

  static void stubborn() throws Exception {
    var a = new Search().down("alpha", 100).stubborn("beta", 500).stubborn("gamma", 900);
    a.report("P6 scope", c -> marked(a, c, null));
    var b = new Search().ok("alpha", 100).stubborn("beta", 500).stubborn("gamma", 900);
    b.report(
        "P6 scope, nobody fails, withTimeout(300 ms)", c -> marked(b, c, Duration.ofMillis(300)));
  }

  static void policies() throws Exception {
    Search.failingFirst()
        .report(
            "   anySuccessfulResultOrThrow",
            c -> {
              try (var scope =
                  StructuredTaskScope.open(Joiner.<String>anySuccessfulResultOrThrow())) {
                c.forEach(scope::fork);
                return scope.join();
              }
            });
    Search.failingFirst()
        .report(
            "   awaitAll",
            c -> {
              try (var scope = StructuredTaskScope.open(Joiner.<String>awaitAll())) {
                var subtasks = new ArrayList<Subtask<String>>();
                for (var call : c) subtasks.add(scope.fork(call));
                return scope.join() + ", states " + subtasks.stream().map(Subtask::state).toList();
              }
            });
    new Search()
        .ok("alpha", 100)
        .ok("beta", 500)
        .ok("gamma", 900)
        .report(
            "   allUntil(two are successful)",
            c -> {
              var successes = new java.util.concurrent.atomic.AtomicInteger();
              try (var scope =
                  StructuredTaskScope.open(
                      Joiner.<String>allUntil(s ->
                          s.state() == Subtask.State.SUCCESS
                              && successes.incrementAndGet() == 2))) {
                c.forEach(scope::fork);
                return scope.join().map(Subtask::state).toList();
              }
            });
  }

  static void misuse() throws Exception {
    show(
        "P7 fork from another thread",
        () -> {
          try (var scope = StructuredTaskScope.open()) {
            var seen =
                new Object() {
                  Throwable e;
                };
            Thread.ofVirtual()
                .start(() -> {
                  try {
                    scope.fork(() -> "x");
                  } catch (Throwable e) {
                    seen.e = e;
                  }
                })
                .join();
            scope.join();
            return seen.e == null ? "allowed" : Search.describe(seen.e);
          }
        });
    show(
        "P7 fork inside a subtask",
        () -> {
          try (var scope = StructuredTaskScope.open()) {
            scope.fork(() -> scope.fork(() -> "x"));
            return scope.join();
          }
        });
    show(
        "P7 Subtask.get() before join()",
        () -> {
          try (var scope = StructuredTaskScope.open()) {
            var a = scope.fork(() -> "x");
            try {
              return a.get();
            } finally {
              scope.join();
            }
          }
        });
    show(
        "P7 fork after join()",
        () -> {
          try (var scope = StructuredTaskScope.open()) {
            scope.join();
            return scope.fork(() -> "x");
          }
        });
    var forgot = new Search().ok("alpha", 100).ok("beta", 500).ok("gamma", 900);
    forgot.report(
        "P7 join() forgotten",
        c -> {
          try (var scope = StructuredTaskScope.open()) {
            c.forEach(scope::fork);
            Thread.sleep(200);
            forgot.mark("end of the block");
            return "ok";
          }
        });
  }

  /**
   * Two requests at once: a scope with a nested scope, and the same number of tasks in two
   * executors.
   */
  static void dump() throws Exception {
    var arrived = new CountDownLatch(10);
    var release = new CountDownLatch(1);
    Callable<String> wait =
        () -> {
          arrived.countDown();
          release.await();
          return "";
        };
    var pool = Executors.newFixedThreadPool(3);
    var perTask =
        Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("per-task-", 0).factory());
    for (int i = 0; i < 3; i++) {
      pool.submit(wait);
      perTask.submit(wait);
    }

    Thread.ofPlatform()
        .name("request-1")
        .start(() -> {
          try (var quote =
              StructuredTaskScope.open(
                  Joiner.awaitAll(),
                  cf ->
                      cf.withName("quote")
                          .withThreadFactory(Thread.ofVirtual().name("supplier-", 0).factory()))) {
            quote.fork(wait);
            quote.fork(wait);
            quote.fork(() -> {
              try (var legs =
                  StructuredTaskScope.open(
                      Joiner.awaitAll(),
                      cf ->
                          cf.withName("legs")
                              .withThreadFactory(Thread.ofVirtual().name("leg-", 0).factory()))) {
                legs.fork(wait);
                legs.fork(wait);
                return legs.join();
              }
            });
            quote.join();
          } catch (InterruptedException e) {
            throw new IllegalStateException(e);
          }
        });
    arrived.await();
    Thread.sleep(100); // let the owners reach join()

    var dir = Files.createTempDirectory("dump");
    var file = dir.resolve("threads.json");
    ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
        .dumpThreads(file.toString(), HotSpotDiagnosticMXBean.ThreadDumpFormat.JSON);
    print(Files.readString(file));
    Files.delete(file);
    Files.delete(dir);
    release.countDown();
    pool.close();
    perTask.close();
  }

  /**
   * One line per container, in the order of the file. Good enough for this format, not a JSON
   * parser.
   */
  static void print(String json) {
    var names = new java.util.HashMap<String, String>();
    var tid =
        Pattern.compile("\"tid\": \"?(\\d+)\"?.*?\"name\": \"(.*?)\"", Pattern.DOTALL)
            .matcher(json);
    while (tid.find()) names.put(tid.group(1), tid.group(2));
    for (var part : json.split("\"container\": ")) {
      var head =
          Pattern.compile("^\"(.*?)\",\\s*\"parent\": (.*?),\\s*\"owner\": (.*?),", Pattern.DOTALL)
              .matcher(part);
      if (!head.find()) continue;
      var inside = new ArrayList<String>();
      var t = Pattern.compile("\"tid\": \"?(\\d+)\"?").matcher(part);
      while (t.find()) inside.add(names.get(t.group(1)));
      var owner = head.group(3).replace("\"", "");
      System.out.printf(
          "P8 %-46s parent %-9s owner %-12s threads %s%n",
          shorten(head.group(1)),
          shorten(head.group(2)),
          names.getOrDefault(owner, owner),
          inside.size() > 5 ? inside.size() : inside);
    }
  }

  static String shorten(String container) {
    return container
        .replace("\"", "")
        .replaceAll("\\\\/.*", "")
        .replace("java.util.concurrent.", "");
  }

  static void show(String what, Callable<?> c) {
    String out;
    try {
      out = String.valueOf(c.call());
    } catch (Throwable e) {
      out = Search.describe(e);
    }
    System.out.printf("%-58s -> %s%n", what, out);
  }
}
