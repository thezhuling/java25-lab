package lab.mix;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;
import lab.mix.data.Trace;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs code step by step. Every line shows the result and the SQL the step has sent; "-" means
 * none, "jpa" and "mybatis" say who has sent it.
 */
class Steps {
  /** The step has failed and is already printed, the transaction still has to see it. */
  static class Failed extends RuntimeException {
    Failed(Throwable cause) {
      super(cause);
    }
  }

  final Database db;
  private final PlatformTransactionManager manager;
  private final JdbcClient jdbc;
  private String id;
  private int printed, before, witnessed;
  static int wrong;

  Steps(Database db, PlatformTransactionManager manager, JdbcClient jdbc) {
    this.db = db;
    this.manager = manager;
    this.jdbc = jdbc;
  }

  /** Fresh data, the body, what is committed, and a comparison with the counters of MySQL. */
  void scenario(String id, String title, Runnable body) {
    db.reset();
    this.id = id;
    System.out.println("\n" + id + " # " + title);
    Trace.SQL.clear();
    printed = witnessed = 0;
    before = db.statements();
    try {
      body.run();
    } catch (Failed e) {
      /* printed */
    }
    int server = db.statements() - before - witnessed;
    boolean same = server == Trace.SQL.size();
    if (!same) wrong++;
    System.out.println(
        id
            + "   = "
            + Trace.SQL.size()
            + " SQL"
            + (same ? "" : " (MYSQL COUNTED " + server + ")")
            + ", committed row 1: "
            + db.committed(1));
  }

  void run(String code, Runnable step) {
    get(
        code,
        () -> {
          step.run();
          return "";
        });
  }

  <T> T get(String code, Callable<T> step) {
    return get(code, step, t -> t);
  }

  /** Prints only what show takes out of the result. */
  <T> T get(String code, Callable<T> step, Function<T, Object> show) {
    try {
      T t = step.call();
      line(code, show.apply(t));
      return t;
    } catch (Failed e) {
      throw e;
    } catch (Throwable t) {
      line(code, "throws " + root(t));
      throw new Failed(t);
    }
  }

  void note(String text) {
    System.out.println(id + "   " + text);
  }

  /** The price of row 1 on the connection of the transaction, and as another client sees it. */
  void witness() {
    witnessed++;
    var here = jdbc.sql("select price from fare where id = 1").query(String.class).single();
    note(
        "  JdbcClient, same connection: %s; another client: %s"
            .formatted(here, db.committed(1).split(" ")[0]));
  }

  void tx(Runnable body) {
    tx(TransactionDefinition.PROPAGATION_REQUIRED, TransactionDefinition.ISOLATION_DEFAULT, body);
  }

  void tx(int propagation, int isolation, Runnable body) {
    var template = new TransactionTemplate(manager);
    template.setPropagationBehavior(propagation);
    template.setIsolationLevel(isolation);
    var status = new boolean[1];
    try {
      template.executeWithoutResult(_ -> {
        body.run();
        status[0] = true;
      });
      line("} commit", "");
    } catch (RuntimeException e) {
      line(status[0] ? "} commit" : "} rollback", status[0] ? "throws " + root(e) : "");
      throw new Failed(e);
    }
  }

  /** The same without printing, for another transaction that belongs to the story. */
  void other(String code, Runnable body) {
    var template = new TransactionTemplate(manager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    run(code, () -> template.executeWithoutResult(_ -> body.run()));
  }

  static String root(Throwable t) {
    String outer = t.getClass().getSimpleName();
    while (t.getCause() != null) t = t.getCause();
    var text = String.valueOf(t.getMessage()).lines().map(String::strip).filter(l -> !l.isEmpty());
    String inner = t.getClass().getSimpleName();
    return (inner.equals(outer) ? "" : outer + " <- ") + inner + ": " + text.findFirst().orElse("");
  }

  private void line(String code, Object result) {
    var sent = List.copyOf(Trace.SQL.subList(printed, Trace.SQL.size()));
    printed = Trace.SQL.size();
    String text = String.valueOf(result);
    System.out.printf(
        "%s   %-62s %s | %s%n", id, code, text, sent.isEmpty() ? "-" : String.join(" ; ", sent));
  }

  <T> T quiet(Supplier<T> work) {
    T t = work.get();
    printed = Trace.SQL.size();
    return t;
  }
}
