package lab.data;

import java.util.Arrays;
import java.util.Scanner;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongFunction;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Boot 4.2.1 in a JVM of its own. One command per line, one answer "R ..." each. */
class Child {
    static final int THREADS = 200;

    final Fares fares;
    final FastFares fast;
    final TransactionTemplate tx, readOnly;
    final Snippets snippets;
    final ConfigurableApplicationContext context;

    Child(ConfigurableApplicationContext context) {
        this.context = context;
        fares = context.getBean(Fares.class);
        fast = context.getBean(FastFares.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        readOnly = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        readOnly.setReadOnly(true);
        snippets = new Snippets(fares, context.getBean(Remarks.class));
    }

    static void run(String[] args) throws Exception {
        var app = new SpringApplication(App.class);
        app.setMainApplicationClass(App.class);     // AOT looks for the classes generated for this one
        try (var context = app.run(args)) {
            var child = new Child(context);
            System.out.println("R ready");
            for (var in = new Scanner(System.in); in.hasNextLine(); ) System.out.println("R " + child.answer(in.nextLine().split(" ")));
        }
    }

    Object answer(String[] c) throws Exception {
        return switch (c[0]) {
            case "default" -> fares.findById(1L).orElseThrow().getCode();
            case "supports" -> fast.findById(1L).orElseThrow().getCode();
            case "derived" -> fares.findByCode("F1").orElseThrow().getCode();
            case "written" -> fares.written("F1").orElseThrow().getCode();
            case "exists" -> fares.existsById(1L);
            case "inside" -> readOnly.execute(_ -> fast.findById(1L).orElseThrow().getCode());
            case "snippet" -> { snippets.run(c[1], tx); yield "ok"; }
            case "load" -> load(c[1].equals("default") ? fares::findById : fast::findById, Integer.parseInt(c[2]));
            case "ping" -> ping();
            case "generated" -> { Caller.watch = true; answer(new String[] {c[1]}); Caller.watch = false; yield Caller.generated; }
            case "port" -> ((WebServerApplicationContext) context).getWebServer().getPort();
            default -> throw new IllegalArgumentException(c[0]);
        };
    }

    /** Median µs of one round trip, one thread, no JPA. */
    double ping() throws Exception {
        var ns = new long[3000];
        try (var connection = context.getBean(DataSource.class).getConnection(); var s = connection.prepareStatement("select 1")) {
            for (int i = 0; i < ns.length; i++) {
                long t = System.nanoTime();
                try (var rows = s.executeQuery()) { rows.next(); }
                ns[i] = System.nanoTime() - t;
            }
        }
        Arrays.sort(ns);
        return ns[ns.length / 2] / 1e3;
    }

    /** Calls per second of 200 virtual threads that share the pool of 10. */
    static double load(LongFunction<?> find, int ms) throws Exception {
        var calls = new LongAdder();
        long start = System.nanoTime(), end = start + ms * 1_000_000L;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = IntStream.range(0, THREADS).mapToObj(_ -> threads.submit(() -> {
                while (System.nanoTime() < end) {
                    find.apply(1 + ThreadLocalRandom.current().nextInt(1000));
                    calls.increment();
                }
            })).toList();
            for (var r : running) r.get();
        }
        return calls.sum() * 1e9 / (System.nanoTime() - start);
    }
}
