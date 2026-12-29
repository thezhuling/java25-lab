package lab.structured;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;

/**
 * Three suppliers in parallel, one fails early: who is still working for nobody? Run with
 * bin/lesson 09-structured-concurrency. This class uses no preview API. The code that does is a
 * resource, see {@link Preview}.
 */
public class StructuredConcurrency {
  public static void main(String[] args) throws Exception {
    System.out.println("JDK " + Runtime.version() + ", every task gets its own virtual thread");
    // shared by all requests and never closed in between, like the pool of a service
    try (var pool = Executors.newVirtualThreadPerTaskExecutor();
        var preview = new Preview()) {
      section("1 CompletableFuture");
      Search.failingFirst()
          .report(
              "P1 allOf().join()",
              c ->
                  CompletableFuture.allOf(start(c, pool).toArray(CompletableFuture[]::new)).join());
      Search.failingFirst()
          .report("P1 join one by one, the failing one first", c -> joinAll(start(c, pool)));
      Search.failingLast()
          .report("P1 join one by one, the failing one last", c -> joinAll(start(c, pool)));
      Search.failingFirst()
          .report(
              "P2 failing one first, then cancel(true) on the others",
              c -> {
                var futures = start(c, pool);
                try {
                  return joinAll(futures);
                } finally {
                  futures.forEach(f -> f.cancel(true));
                  System.out.println(
                      "P2 isCancelled: "
                          + futures.stream().map(CompletableFuture::isCancelled).toList());
                }
              });

      section("2 virtual threads + Future");
      for (boolean first : new boolean[] {true, false}) {
        var order = first ? "failing one first" : "failing one last";
        var search = first ? Search.failingFirst() : Search.failingLast();
        search.report("P3 get in order, no cancel, " + order, c -> inOrder(search, c, false));
        var again = first ? Search.failingFirst() : Search.failingLast();
        again.report("P3 get in order, cancel in finally, " + order, c -> inOrder(again, c, true));
      }
      Search.failingLast()
          .report(
              "P4 by completion, deadline, cancel; failing one last",
              c -> byHand(c, Duration.ofSeconds(2)));

      section("3 structured concurrency (child JVM with --enable-preview)");
      preview.scopes("core");

      section("4 a limit of 300 ms for the whole group; the suppliers need 250, 500 and 750 ms");
      slow()
          .report(
              "P5 Future.get(300 ms), one after another",
              c -> {
                try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                  var futures = c.stream().map(e::submit).toList();
                  var out = new ArrayList<String>();
                  for (var f : futures) out.add(f.get(300, MILLISECONDS));
                  return out;
                }
              });
      slow()
          .report("P5 by completion, one deadline, cancel", c -> byHand(c, Duration.ofMillis(300)));
      slow()
          .report(
              "P5 invokeAll(tasks, 300 ms)",
              c -> {
                try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                  return e.invokeAll(c, 300, MILLISECONDS).stream().map(Future::state).toList();
                }
              });
      slow()
          .report(
              "P5 CompletableFuture.allOf().orTimeout(300 ms)",
              c ->
                  CompletableFuture.allOf(start(c, pool).toArray(CompletableFuture[]::new))
                      .orTimeout(300, MILLISECONDS)
                      .join());
      preview.scopes("timeout");

      section("5 beta and gamma ignore interrupts");
      new Search()
          .down("alpha", 100)
          .stubborn("beta", 500)
          .stubborn("gamma", 900)
          .report(
              "P6 virtual threads + Future, cancelled by hand",
              c -> byHand(c, Duration.ofSeconds(2)));
      preview.scopes("stubborn");

      section("6 policies");
      preview.scopes("policies");
      section("7 misuse");
      preview.scopes("misuse");
      section("8 JSON thread dump");
      preview.scopes("dump");
      section("9 why it is too early to rely on it");
      preview.evidence();
    }
  }

  static Search slow() {
    return new Search().ok("alpha", 250).ok("beta", 500).ok("gamma", 750);
  }

  static List<CompletableFuture<String>> start(List<Callable<String>> calls, ExecutorService pool) {
    return calls.stream()
        .map(c ->
            CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return c.call();
                  } catch (RuntimeException e) {
                    throw e;
                  } catch (Exception e) {
                    throw new CompletionException(e);
                  }
                },
                pool))
        .toList();
  }

  static List<String> joinAll(List<CompletableFuture<String>> futures) {
    return futures.stream().map(CompletableFuture::join).toList();
  }

  static List<String> inOrder(Search search, List<Callable<String>> calls, boolean cancel)
      throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = calls.stream().map(executor::submit).toList();
      try {
        var out = new ArrayList<String>();
        for (var f : futures) out.add(f.get());
        return out;
      } catch (ExecutionException e) {
        search.mark("get throws");
        throw e;
      } finally {
        if (cancel) futures.forEach(f -> f.cancel(true));
      }
    }
  }

  /**
   * What a scope does, without a scope. Leave out one of the three marked parts and it still works,
   * until a supplier is slow.
   */
  static List<String> byHand(List<Callable<String>> calls, Duration timeout)
      throws InterruptedException, ExecutionException, TimeoutException {
    long deadline = System.nanoTime() + timeout.toNanos(); // 1 one limit for all of them
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var done = new ExecutorCompletionService<String>(executor); // 2 whoever is ready first
      var futures = new ArrayList<Future<String>>();
      try {
        for (var c : calls) futures.add(done.submit(c));
        for (int i = 0; i < calls.size(); i++) {
          var next = done.poll(deadline - System.nanoTime(), NANOSECONDS);
          if (next == null) throw new TimeoutException("group limit " + timeout);
          next.get();
        }
        return futures.stream().map(Future::resultNow).toList();
      } finally {
        futures.forEach(f -> f.cancel(true)); // 3 before close(), which waits
      }
    }
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }
}
