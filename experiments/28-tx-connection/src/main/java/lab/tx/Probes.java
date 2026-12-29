package lab.tx;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.hibernate.Session;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Where in a transaction is a connection borrowed? No clocks, only counts. Prints "T label | value"
 * lines, the parent puts them side by side.
 */
public class Probes {
  static App.Lab lab;

  public static void main(String[] args) throws Exception {
    try (var opened = new App.Lab(args)) {
      lab = opened;
      for (var kind : new String[] {"jdbc", "jpa"})
        new TransactionTemplate(lab.manager(kind))
            .executeWithoutResult(
                s -> lab.sql(kind, 1)); // the lazy proxy borrows once to learn the defaults
      for (var kind : new String[] {"jpa", "jdbc"}) {
        step("P6 " + kind + "  no SQL at all", kind, d -> {}, () -> {});
        step("P6 " + kind + "  no SQL, readOnly", kind, d -> d.setReadOnly(true), () -> {});
        step(
            "P6 " + kind + "  no SQL, SERIALIZABLE",
            kind,
            d -> d.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE),
            () -> {});
        step("P6 " + kind + "  no SQL, timeout 5 s", kind, d -> d.setTimeout(5), () -> {});
        step("P6 " + kind + "  after the first SQL", kind, d -> {}, () -> lab.sql(kind, 1));
      }
      var annotated = new String[1];
      lab.watch.reset();
      lab.context
          .getBean(App.Quotes.class)
          .remoteThenSql(() -> annotated[0] = "" + lab.watch.out.get());
      say(
          "P6 jpa  no SQL yet, @Transactional method",
          annotated[0] + " / " + lab.watch.borrowed.sum());
      lab.jdbcManager.setEnforceReadOnly(true);
      step(
          "P6 jdbc  no SQL, readOnly, enforceReadOnly=true",
          "jdbc",
          d -> d.setReadOnly(true),
          () -> {});
      lab.jdbcManager.setEnforceReadOnly(false);
      for (var kind : new String[] {"jpa", "jdbc"}) {
        var d = new DefaultTransactionDefinition();
        d.setReadOnly(true);
        d.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        say(
            "P6 " + kind + "  readOnly + READ_COMMITTED, what the server says",
            new TransactionTemplate(lab.manager(kind), d).execute(s -> settings(kind)));
        say(
            "P6 " + kind + "  ... and in the next transaction",
            new TransactionTemplate(lab.manager(kind)).execute(s -> settings(kind)));
      }

      step(
          "P7 jpa  getReference(id)",
          "jpa",
          d -> {},
          () -> lab.em.getReference(App.Fare.class, 2L));
      step("P7 jpa  find(id)", "jpa", d -> {}, () -> lab.em.find(App.Fare.class, 2L));
      step(
          "P7 jpa  persist, auto_increment key",
          "jpa",
          d -> {},
          () -> lab.em.persist(new App.AutoId()));
      step(
          "P7 jpa  persist, key set by hand",
          "jpa",
          d -> {},
          () -> {
            var g = new App.GivenId();
            g.id = System.nanoTime();
            lab.em.persist(g);
          });
      step(
          "P7 jpa  connection.getMetaData()",
          "jpa",
          d -> {},
          () -> lab.em.unwrap(Session.class).doWork(c -> c.getMetaData()));
      for (var kind : new String[] {"jpa", "jdbc"}) {
        var seen = new int[1];
        new TransactionTemplate(lab.manager(kind))
            .executeWithoutResult(s -> {
              lab.sql(kind, 1);
              TransactionSynchronizationManager.registerSynchronization(
                  new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                      seen[0] = lab.watch.out.get();
                    }
                  });
            });
        say(
            "P7 " + kind + "  in afterCommit, SQL ran before",
            seen[0] + " / after the template returned: " + lab.watch.out.get());
      }
      nested("optional: REQUIRES_NEW, outer has no SQL yet: most at once", false);
      nested("optional: REQUIRES_NEW, outer ran SQL before: most at once", true);

      for (var kind : new String[] {"jpa", "repository", "jdbc"})
        for (boolean caught : new boolean[] {false, true}) exhausted(kind, caught);
    }
  }

  /**
   * Connections that are out after the work, where the remote call would be / borrowed until the
   * transaction has ended.
   */
  static void step(
      String label, String kind, Consumer<DefaultTransactionDefinition> options, Runnable work) {
    var d = new DefaultTransactionDefinition();
    options.accept(d);
    lab.watch.reset();
    var out = new int[1];
    try {
      new TransactionTemplate(lab.manager(kind), d)
          .executeWithoutResult(s -> {
            work.run();
            out[0] = lab.watch.out.get();
          });
      say(label, out[0] + " / " + lab.watch.borrowed.sum());
    } catch (CannotCreateTransactionException e) {
      say(
          label,
          "borrowed "
              + lab.watch.borrowed.sum()
              + ", then no transaction at all: "
              + e.getMostSpecificCause().getMessage());
    }
  }

  static String settings(String kind) {
    var sql =
        "select concat(@@session.transaction_isolation, ', read_only=',"
            + " @@session.transaction_read_only, ', autocommit=', @@session.autocommit)";
    return kind.equals("jpa")
        ? (String) lab.em.createNativeQuery(sql, String.class).getSingleResult()
        : lab.jdbc.queryForObject(sql, String.class);
  }

  static void nested(String label, boolean sqlBefore) {
    PlatformTransactionManager manager = lab.jpaManager;
    lab.watch.reset();
    new TransactionTemplate(manager)
        .executeWithoutResult(s -> {
          if (sqlBefore) lab.sql("jpa", 1);
          new TransactionTemplate(
                  manager,
                  new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW))
              .executeWithoutResult(s2 -> lab.sql("jpa", 2));
        });
    say(label, "" + lab.watch.peak.get());
  }

  /**
   * Somebody else has every connection. Who notices, and has the remote system already been called?
   */
  static void exhausted(String kind, boolean caught) throws Exception {
    var others = new java.sql.Connection[lab.pool.getMaximumPoolSize()];
    for (int i = 0; i < others.length; i++) others[i] = lab.pool.getConnection();
    var remoteCalls = new AtomicInteger();
    String result, inside = "";
    var seen = new String[1];
    try {
      new TransactionTemplate(lab.manager(kind))
          .executeWithoutResult(s -> {
            remoteCalls.incrementAndGet();
            if (!caught) lab.sql(kind, 1);
            else
              try {
                lab.sql(kind, 1);
              } catch (DataAccessException e) {
                seen[0] = e.getClass().getSimpleName();
              }
          });
      result = "returned normally";
    } catch (RuntimeException e) {
      result =
          e.getClass().getSimpleName()
              + (e instanceof DataAccessException
                  ? " (a DataAccessException)"
                  : " (not a DataAccessException)");
    } finally {
      for (var c : others) c.close();
    }
    if (seen[0] != null) inside = ", the method caught " + seen[0];
    say(
        "P8 "
            + (kind.equals("jpa")
                ? "jpa, EntityManager"
                : kind.equals("jdbc") ? kind : "jpa, repository")
            + "  pool exhausted"
            + (caught ? ", method catches DataAccessException" : ""),
        "remote calls " + remoteCalls + inside + ", caller sees: " + result);
  }

  static void say(String label, String value) {
    System.out.println("T " + label + " | " + value);
  }
}
