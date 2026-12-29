package lab.tx;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.support.TransactionTemplate;

/** One variant, one JVM. Prints one line that starts with "R " for the parent. */
public class Load {
    /** args: jpa or jdbc, the order of the steps, number of requests (0: ten requests one after another), options of Spring */
    public static void main(String[] args) throws Exception {
        String kind = args[0], order = args[1];
        int requests = Integer.parseInt(args[2]);
        try (var lab = new App.Lab(java.util.Arrays.copyOfRange(args, 3, args.length))) {
            var tx = new TransactionTemplate(lab.manager(kind));
            for (int i = 0; i < 3; i++) batch(lab, tx, kind, order, 300, 5);     // warm-up, the same for every variant
            if (requests == 0) for (int i = 0; i < 50; i++) request(lab, tx, kind, order, i, 1);
            Thread.sleep(200);
            var registry = new SimpleMeterRegistry();
            lab.pool.setMetricRegistry(registry);
            lab.watch.reset();
            double elapsed = 0;
            int failed = 0;
            if (requests == 0) for (int i = 0; i < 10; i++) request(lab, tx, kind, order, i, Main.REMOTE_MS);
            else {
                var r = batch(lab, tx, kind, order, requests, Main.REMOTE_MS);
                elapsed = r[0];
                failed = (int) r[1];
            }
            System.out.printf("R %.3f %.3f %.3f %.3f %d %d %d%n", elapsed, lab.watch.meanWaitedMs(), lab.watch.meanHeldMs(),
                    registry.get("hikaricp.connections.usage").timer().mean(TimeUnit.MILLISECONDS), lab.watch.borrowed.sum(), lab.watch.peak.get(), failed);
        }
    }

    static void request(App.Lab lab, TransactionTemplate tx, String kind, String order, int i, long remoteMs) {
        long id = 1 + i % Db.ROWS;
        switch (order) {
            case "remote-sql" -> tx.executeWithoutResult(s -> { App.remote(remoteMs); lab.sql(kind, id); });
            case "sql-remote" -> tx.executeWithoutResult(s -> { lab.sql(kind, id); App.remote(remoteMs); });
            case "outside" -> { App.remote(remoteMs); tx.executeWithoutResult(s -> lab.sql(kind, id)); }
            default -> throw new IllegalArgumentException(order);
        }
    }

    /** All at the same moment, each in its own virtual thread. Milliseconds until the last one is done, and how many failed. */
    static double[] batch(App.Lab lab, TransactionTemplate tx, String kind, String order, int requests, long remoteMs) throws Exception {
        var start = new CountDownLatch(1);
        var failed = new AtomicInteger();
        long t0;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n = 0; n < requests; n++) {
                int i = n;
                threads.submit(() -> {
                    start.await();
                    try { request(lab, tx, kind, order, i, remoteMs); }
                    catch (RuntimeException e) { if (failed.getAndIncrement() == 0) System.out.println("FAILURE " + e); }
                    return null;
                });
            }
            Thread.sleep(50);
            t0 = System.nanoTime();
            start.countDown();
        }
        return new double[] {(System.nanoTime() - t0) / 1e6, failed.get()};
    }
}
