import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;

/**
 * Not compiled by Maven. ScopedValues starts it with: java --enable-preview --source 25
 * ForkDemo.java
 */
public class ForkDemo {
  static final ScopedValue<String> ID = ScopedValue.newInstance();
  static final ThreadLocal<String> LOCAL = new ThreadLocal<>();
  static final InheritableThreadLocal<String> INHERITABLE = new InheritableThreadLocal<>();

  public static void main(String[] args) throws Exception {
    LOCAL.set("A");
    INHERITABLE.set("A");
    ScopedValue.where(ID, "A")
        .call(() -> {
          show("forked subtask: ScopedValue", () -> inFork(() -> ID.orElse("unbound")));
          show("forked subtask: ThreadLocal", () -> inFork(LOCAL::get));
          show("forked subtask: InheritableThreadLocal", () -> inFork(INHERITABLE::get));
          show(
              "forked subtask of a forked subtask: ScopedValue",
              () -> inFork(() -> inFork(() -> ID.orElse("unbound"))));
          show(
              "plain virtual thread executor in a forked subtask",
              () ->
                  inFork(() -> {
                    try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                      return e.submit(() -> ID.orElse("unbound")).get();
                    }
                  }));
          show(
              "bound again before open",
              () -> ScopedValue.where(ID, "B").call(() -> inFork(ID::get)));
          show(
              "bound again between open and fork",
              () -> {
                try (var scope = StructuredTaskScope.open()) {
                  return ScopedValue.where(ID, "B").call(() -> scope.fork(ID::get).get());
                }
              });
          return null;
        });
  }

  static String inFork(Callable<String> task) throws Exception {
    try (var scope = StructuredTaskScope.open()) {
      var subtask = scope.fork(task);
      scope.join();
      return subtask.get();
    }
  }

  static void show(String what, Callable<String> c) {
    String out;
    try {
      out = c.call();
    } catch (Throwable t) {
      out = "ERROR " + t;
    }
    System.out.printf("P7 %-73s -> %s%n", what, out);
  }
}
