package lab.jpa;

import java.util.List;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs code step by step and prints which SQL each step has sent. What comes after the end of a transaction body is sent by the commit. */
class Steps {
    /** A step has failed and has already been printed. */
    static class Failed extends RuntimeException {
        Failed(Throwable cause) { super(cause); }
    }

    private final Database db;
    private final PlatformTransactionManager manager;
    private String id;
    private int printed, before, refused;
    int wrong;

    Steps(Database db, PlatformTransactionManager manager) {
        this.db = db;
        this.manager = manager;
    }

    /** Fresh data, then the body, then the totals and what is really in the database. expected is -1 when there is nothing to compare with. */
    void scenario(String id, String title, int expected, Runnable body) {
        db.reset();
        this.id = id;
        System.out.println("\n" + id + " # " + title);
        Trace.SQL.clear();
        printed = 0;
        refused = 0;
        before = db.statements();
        try { body.run(); } catch (Failed e) { /* printed */ }
        int total = Trace.SQL.size(), server = db.statements() - before;
        boolean same = server == total - refused;
        System.out.printf("%s = %d SQL%s%s; in the database: %s%n", id, total, refused == 0 ? "" : ", but the driver has refused to send " + refused, same ? "" : " (THE SERVER COUNTED " + server + ")", db.state(id.startsWith("O")));
        if (!same) wrong++;
        if (expected >= 0) {
            if (expected != total) wrong++;
            System.out.println(id + (expected == total ? " as derived" : " WRONG, derived " + expected));
        }
    }

    /** Work before the first step that does not belong to the count. */
    <T> T prepare(Supplier<T> work) {
        T t = work.get();
        Trace.SQL.clear();
        before = db.statements();
        return t;
    }

    void run(String code, Runnable step) { get(code, () -> { step.run(); return null; }); }

    <T> T get(String code, Supplier<T> step) {
        if (Main.LOG) System.out.println(id + " > " + code);
        try {
            T t = step.get();
            sent(code, "");
            return t;
        } catch (Failed e) {
            throw e;
        } catch (RuntimeException e) {
            var text = describe(e);
            if (text.contains("Connection is read-only")) refused++;     // the driver says so, without asking the server
            sent(code, text);
            throw new Failed(e);
        }
    }

    void note(String text) { System.out.println(id + "   " + text); }

    void tx(Runnable body) { tx("", TransactionDefinition.PROPAGATION_REQUIRED, false, body); }

    void readOnly(Runnable body) { tx("", TransactionDefinition.PROPAGATION_REQUIRED, true, body); }

    void tx(String name, int propagation, boolean readOnly, Runnable body) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(propagation);
        template.setReadOnly(readOnly);
        try {
            template.executeWithoutResult(_ -> {
                body.run();
                if (Main.LOG) System.out.println(id + " > " + name + "commit");
            });
            sent(name + "commit", "");
        } catch (Failed e) {
            sent(name + "rollback", "");
            throw e;
        } catch (RuntimeException e) {
            sent(name + "commit", describe(e));
            throw new Failed(e);
        }
    }

    private void sent(String code, String error) {
        List<String> sql = Trace.SQL.subList(printed, Trace.SQL.size());
        System.out.printf("%s   %-46s %s%n", id, code, sql.isEmpty() ? "-" : String.join("; ", sql.stream().map(Steps::brief).toList()));
        if (!error.isEmpty()) System.out.printf("%s   %-46s throws %s%n", id, "", error);
        printed = Trace.SQL.size();
    }

    static String brief(String sql) { return sql.replaceFirst("^(select) (?!count).*? from", "$1 .. from"); }

    static String describe(Throwable e) {
        var cause = e;
        while (cause.getCause() != null) cause = cause.getCause();
        return e.getClass().getSimpleName() + (cause == e ? "" : " <- " + cause.getClass().getSimpleName()) + ": " + cause.getMessage().lines().findFirst().orElse("");
    }
}
