package lab.scoped;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.slf4j.MDC;

/**
 * A trace id in a ThreadLocal, in the MDC and in a scoped value: who can read it where? Run with
 * bin/lesson 08-scoped-values.
 */
public class ScopedValues {
  static final ScopedValue<String> ID = ScopedValue.newInstance();
  static final ThreadLocal<String> LOCAL = new ThreadLocal<>();
  static final InheritableThreadLocal<String> INHERITABLE = new InheritableThreadLocal<>();

  interface Way {
    String read(Callable<String> task) throws Exception;
  }

  public static void main(String[] args) throws Exception {
    rules();
    crossing();
    reusedThreads();
    carriedByHand();
    fork();
    caches();
    BootPart.run();
  }

  // --- one thread

  static void rules() {
    section("1 one thread");
    show(
        "P1 methods that could change a binding",
        () ->
            Stream.of(ScopedValue.class.getMethods())
                .map(m -> m.getName())
                .filter(n -> n.startsWith("set") || n.startsWith("remove"))
                .toList());
    show(
        "P1 outer, inner, outer again",
        () ->
            ScopedValue.where(ID, "A")
                .call(() -> {
                  var seen = new ArrayList<>(List.of(ID.get()));
                  ScopedValue.where(ID, "B").run(() -> seen.add(ID.get()));
                  seen.add(ID.get());
                  return seen;
                }));
    show(
        "P1 outer, after the inner block threw",
        () ->
            ScopedValue.where(ID, "A")
                .call(() -> {
                  try {
                    ScopedValue.where(ID, "B")
                        .run(() -> {
                          throw new IllegalStateException();
                        });
                  } catch (IllegalStateException expected) {
                  }
                  return ID.get();
                }));
    show("P1 get outside", ID::get);
    show("P1 isBound / orElse outside", () -> ID.isBound() + " / " + ID.orElse("none"));
    show(
        "P1 call passes a checked exception on",
        () ->
            ScopedValue.where(ID, "A")
                .call(() -> {
                  throw new IOException("from " + ID.get());
                }));

    show(
        "P2 a bound ArrayList, changed by a callee",
        () -> {
          var names = ScopedValue.<List<String>>newInstance();
          var list = new ArrayList<>(List.of("alpha"));
          ScopedValue.where(names, list).run(() -> names.get().add("intruder"));
          return list;
        });
    show(
        "P2 Stream built inside, consumed inside",
        () ->
            ScopedValue.where(ID, "A").call(() -> Stream.of(1, 2).map(i -> ID.get() + i).toList()));
    show(
        "P2 Stream built inside, consumed outside",
        () ->
            ScopedValue.where(ID, "A").call(() -> Stream.of(1, 2).map(i -> ID.get() + i)).toList());
  }

  // --- other threads

  static void crossing() throws Exception {
    section("2 the submitter has the id \"A\", what does the task read");
    System.out.printf(
        "%-50s %-12s %-12s %-12s %s%n", "", "ThreadLocal", "Inheritable", "MDC", "ScopedValue");
    try (var pool = Executors.newFixedThreadPool(1);
        var perTask = Executors.newVirtualThreadPerTaskExecutor()) {
      var ways = new LinkedHashMap<String, Way>();
      ways.put("same thread", Callable::call);
      pool.submit(() -> {}).get(); // the worker exists before the request arrives
      ways.put("thread pool, worker already there", t -> pool.submit(t).get());
      ways.put("new virtual thread per task", t -> perTask.submit(t).get());
      ways.put("new Thread", t -> thread(t, false));
      ways.put("Thread.startVirtualThread", t -> thread(t, true));
      ways.put(
          "CompletableFuture.supplyAsync, common pool",
          t -> CompletableFuture.supplyAsync(() -> unchecked(t)).get());
      ways.put(
          "CompletableFuture.supplyAsync, that thread pool",
          t -> CompletableFuture.supplyAsync(() -> unchecked(t), pool).get());
      for (var w : ways.entrySet())
        withId(
            "A",
            () -> {
              System.out.printf(
                  "P3 %-47s %-12s %-12s %-12s %s%n",
                  w.getKey(),
                  w.getValue().read(LOCAL::get),
                  w.getValue().read(INHERITABLE::get),
                  w.getValue().read(() -> MDC.get("id")),
                  w.getValue().read(() -> ID.orElse("unbound")));
              return null;
            });
    }
  }

  static String thread(Callable<String> t, boolean virtual) throws Exception {
    var result = new FutureTask<>(t);
    if (virtual) Thread.startVirtualThread(result);
    else new Thread(result).start();
    return result.get();
  }

  static void reusedThreads() throws Exception {
    section("3 threads that serve more than one request");
    for (var type : List.of("pool of 1", "virtual per task")) {
      try (var e =
          type.startsWith("pool")
              ? Executors.newFixedThreadPool(1)
              : Executors.newVirtualThreadPerTaskExecutor()) {
        var read = new ArrayList<String>();
        for (var id : List.of("A", "B", "C"))
          read.add(id + " reads " + withId(id, () -> e.submit(INHERITABLE::get).get()));
        show("P4 InheritableThreadLocal, " + type, () -> read);
      }
    }
    for (var type : List.of("pool of 1", "virtual per task")) {
      try (var e =
          type.startsWith("pool")
              ? Executors.newFixedThreadPool(1)
              : Executors.newVirtualThreadPerTaskExecutor()) {
        e.submit(
                () -> {
                  LOCAL.set("A");
                  MDC.put("id", "A");
                })
            .get(); // no remove
        show(
            "P5 next task after a forgotten remove, " + type,
            () -> e.submit(() -> "ThreadLocal " + LOCAL.get() + ", MDC " + MDC.get("id")).get());
        e.submit(() -> ScopedValue.where(ID, "A").run(ID::get)).get();
        show(
            "P5 next task after a scoped value, " + type,
            () -> e.submit(() -> ID.orElse("unbound")).get());
      }
    }
  }

  // --- carrying it over

  static void carriedByHand() throws Exception {
    section("4 carried by hand, no preview feature needed");
    try (var pool = Executors.newFixedThreadPool(1)) {
      pool.submit(() -> {}).get();
      withId(
          "A",
          () -> {
            show(
                "P6 ThreadLocal, set and remove in the task",
                () -> {
                  var id = LOCAL.get();
                  return pool.submit(
                          () -> {
                            LOCAL.set(id);
                            try {
                              return LOCAL.get();
                            } finally {
                              LOCAL.remove();
                            }
                          })
                      .get();
                });
            show(
                "P6 MDC, map copied before the submit",
                () -> {
                  var map = MDC.getCopyOfContextMap();
                  return pool.submit(
                          () -> {
                            MDC.setContextMap(map);
                            try {
                              return MDC.get("id");
                            } finally {
                              MDC.clear();
                            }
                          })
                      .get();
                });
            show(
                "P6 ScopedValue, value taken before the submit",
                () -> {
                  var id = ID.get();
                  return pool.submit(() -> ScopedValue.where(ID, id).call(ID::get)).get();
                });
            show(
                "P6 ScopedValue, value taken inside the task",
                () ->
                    CompletableFuture.supplyAsync(
                            () -> ScopedValue.where(ID, ID.get()).call(ID::get), pool)
                        .get());
            show(
                "P6 the worker afterwards",
                () ->
                    pool.submit(
                            () -> LOCAL.get() + ", " + MDC.get("id") + ", " + ID.orElse("unbound"))
                        .get());
            return null;
          });
    }
    show(
        "P6 full pool, CallerRunsPolicy, task ends with MDC.clear: submitter keeps",
        () ->
            callerRuns(task -> {
              var map = MDC.getCopyOfContextMap();
              return () -> {
                MDC.setContextMap(map);
                try {
                  task.run();
                } finally {
                  MDC.clear();
                }
              };
            }));
    show(
        "P6 the same, task puts the previous map back: submitter keeps",
        () ->
            callerRuns(task -> {
              var map = MDC.getCopyOfContextMap();
              return () -> {
                var before = MDC.getCopyOfContextMap();
                MDC.setContextMap(map);
                try {
                  task.run();
                } finally {
                  if (before == null) MDC.clear();
                  else MDC.setContextMap(before);
                }
              };
            }));
    show(
        "P6 the same with a scoped value: submitter keeps",
        () ->
            callerRuns(task -> {
              var id = ID.get();
              return () -> ScopedValue.where(ID, id).run(task);
            }));
  }

  interface Wrap {
    Runnable wrap(Runnable task);
  }

  /**
   * One worker that is busy and a queue of one that is full, so the third task runs in the
   * submitting thread.
   */
  static String callerRuns(Wrap wrap) throws Exception {
    var release = new CountDownLatch(1);
    try (var pool =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1),
            new ThreadPoolExecutor.CallerRunsPolicy())) {
      return withId(
          "A",
          () -> {
            pool.execute(() ->
                unchecked(() -> {
                  release.await();
                  return null;
                }));
            pool.execute(() -> {});
            var ranIn = new Thread[1];
            pool.execute(wrap.wrap(() -> ranIn[0] = Thread.currentThread()));
            release.countDown();
            return "MDC "
                + MDC.get("id")
                + ", ScopedValue "
                + ID.orElse("unbound")
                + ", ran in the submitter: "
                + (ranIn[0] == Thread.currentThread());
          });
    }
  }

  // --- the only automatic way

  /**
   * StructuredTaskScope is a preview API, so it runs from source in a JVM of its own. This class
   * needs no preview feature.
   */
  static void fork() throws Exception {
    section("5 StructuredTaskScope (preview in JDK 25), in a child JVM");
    var dir = Files.createTempDirectory("scoped-values");
    var source = dir.resolve("ForkDemo.java");
    try (var in = ScopedValues.class.getResourceAsStream("/ForkDemo.java")) {
      Files.copy(in, source);
    }
    try {
      java("--enable-preview", "--source", "25", source.toString());
      System.out.println("P7 without --enable-preview:");
      java("--source", "25", source.toString());
    } finally {
      Files.delete(source);
      Files.delete(dir);
    }
  }

  static void java(String... args) throws Exception {
    var cmd = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java"));
    cmd.addAll(List.of(args));
    var p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    p.onExit().orTimeout(30, TimeUnit.SECONDS).exceptionally(_ -> p.destroyForcibly());
    try (var out = p.inputReader()) {
      out.lines()
          .filter(l -> l.startsWith("P7") || l.contains("error:"))
          .forEach(l -> System.out.println(l.replaceAll("^/.*/", "   ")));
    }
    System.out.println("P7 exit code " + p.waitFor());
  }

  // --- ThreadLocal as a cache

  static void caches() throws Exception {
    section("6 a ThreadLocal that caches an expensive object, 1000 tasks");
    for (var type : List.of("pool of 8", "virtual per task")) {
      var created = new AtomicInteger();
      var cache =
          ThreadLocal.withInitial(() -> {
            created.incrementAndGet();
            return new java.text.SimpleDateFormat("yyyy-MM-dd");
          });
      try (ExecutorService e =
          type.startsWith("pool")
              ? Executors.newFixedThreadPool(8)
              : Executors.newVirtualThreadPerTaskExecutor()) {
        for (int i = 0; i < 1000; i++) e.submit(() -> cache.get().format(new java.util.Date(0)));
      }
      show("P8 objects created, " + type, created::get);
    }
  }

  // --- helpers

  /** Everything set the usual way, and cleaned up the usual way. */
  static <T> T withId(String id, Callable<T> body) throws Exception {
    LOCAL.set(id);
    INHERITABLE.set(id);
    MDC.put("id", id);
    try {
      return ScopedValue.where(ID, id).call(body::call);
    } finally {
      LOCAL.remove();
      INHERITABLE.remove();
      MDC.remove("id");
    }
  }

  static <T> T unchecked(Callable<T> c) {
    try {
      return c.call();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }

  static void show(String what, Callable<?> c) {
    String out;
    try {
      out = String.valueOf(c.call());
    } catch (Throwable t) {
      var root = t;
      while (root.getCause() != null) root = root.getCause();
      out = "ERROR " + root.getClass().getSimpleName() + ": " + root.getMessage();
    }
    System.out.printf("%-76s -> %s%n", what, out);
  }
}
