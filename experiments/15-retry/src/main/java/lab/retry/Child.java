package lab.retry;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** One variant in one JVM. */
class Child {
    static final int RATE = 400, BURST = 600;
    static final int BEFORE_MS = 500, OUTAGE_MS = 1500, AFTER_MS = Retry.SMALL ? 1500 : 3500, TOTAL_MS = BEFORE_MS + OUTAGE_MS + AFTER_MS;
    static final int GOOD_MS = 1000, STORM_QUEUE = 400, BURST_QUEUE = 60;

    record Result(long arrivedMs, double tookMs, boolean ok, int requests) {
        boolean good() { return ok && tookMs <= GOOD_MS; }
    }

    static void run(String[] args) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(Clients.class)) {
            var client = context.getBean(args[1], Clients.Client.class);
            Clients.supplier = new Supplier(STORM_QUEUE);
            for (int i = 0; i < 5; i++) { together(client, 40); }
            if (args[0].equals("storm")) storm(client); else burst(client);
        }
        System.exit(0);
    }

    static Result call(Clients.Client client, long arrivedMs) {
        var call = new Clients.Call();
        long t = System.nanoTime();
        boolean ok = true;
        try { client.call(call); } catch (RuntimeException e) { ok = false; }
        return new Result(arrivedMs, (System.nanoTime() - t) / 1e6, ok, call.requests.get());
    }

    static List<Result> together(Clients.Client client, int calls) throws Exception {
        var results = new ArrayList<Result>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<java.util.concurrent.Future<Result>>();
            for (int i = 0; i < calls; i++) futures.add(executor.submit(() -> call(client, 0)));
            for (var f : futures) results.add(f.get());
        }
        return results;
    }

    /** RATE calls per second arrive, whatever happened to the ones before. The supplier freezes in between. */
    static void storm(Clients.Client client) throws Exception {
        var supplier = new Supplier(STORM_QUEUE);
        Clients.supplier = supplier;
        var results = new ArrayList<Result>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<java.util.concurrent.Future<Result>>();
            long start = System.nanoTime();
            Thread.ofPlatform().daemon().start(() -> {
                sleepUntil(start, BEFORE_MS); supplier.freeze();
                sleepUntil(start, BEFORE_MS + OUTAGE_MS); supplier.thaw();
            });
            for (int i = 0; i < RATE * TOTAL_MS / 1000; i++) {
                long at = i * 1000L / RATE;
                sleepUntil(start, at);
                futures.add(executor.submit(() -> call(client, at)));
            }
            for (var f : futures) results.add(f.get());
        }
        int end = BEFORE_MS + OUTAGE_MS;
        var hit = results.stream().filter(r -> r.arrivedMs >= BEFORE_MS && r.arrivedMs < end).toList();
        System.out.printf("R %.2f %.0f %d %d %.1f %.1f %.1f %d%n",
                hit.stream().mapToInt(Result::requests).average().orElseThrow(), receivedPerSecond(supplier, BEFORE_MS, end) * OUTAGE_MS / 1000,
                recovery(results, end), peak(supplier), share(results, 0, TOTAL_MS), share(results, end, TOTAL_MS),
                100.0 * hit.stream().filter(Result::ok).count() / hit.size(),
                (long) percentile(results.stream().filter(Result::ok).map(Result::tookMs).sorted().toList(), 0.99));
        var line = new StringBuilder("T ");
        for (int t = 0; t < TOTAL_MS; t += 500) line.append("%.0f/%.0f%% ".formatted(receivedPerSecond(supplier, t, t + 500), share(results, t, t + 500)));
        System.out.println(line);
    }

    /** The first of five 100 ms steps in a row in which 95% of the arriving calls are good; -1 if there is none. */
    static long recovery(List<Result> results, int end) {
        int row = 0;
        for (int t = end; t < TOTAL_MS; t += 100) {
            row = share(results, t, t + 100) >= 95 ? row + 1 : 0;
            if (row == 5) return t - 400 - end;
        }
        return -1;
    }

    static double share(List<Result> results, int from, int to) {
        var some = results.stream().filter(r -> r.arrivedMs >= from && r.arrivedMs < to).toList();
        return 100.0 * some.stream().filter(Result::good).count() / some.size();
    }

    static double receivedPerSecond(Supplier s, int from, int to) {
        int n = 0;
        for (int b = from / Supplier.BUCKET_MS; b < to / Supplier.BUCKET_MS; b++) n += s.perBucket[b].get();
        return n * 1000.0 / (to - from);
    }

    static int peak(Supplier s) {
        int max = 0;
        for (var b : s.perBucket) max = Math.max(max, b.get());
        return max;
    }

    /** BURST calls at the same moment, for example because a cache entry expired. Nothing is broken. */
    static void burst(Clients.Client client) throws Exception {
        var supplier = new Supplier(BURST_QUEUE);
        Clients.supplier = supplier;
        long t = System.nanoTime();
        var results = together(client, BURST);
        System.out.printf("R %.2f %d %.0f%n", supplier.received.get() / (double) BURST, results.stream().filter(Result::ok).count(), (System.nanoTime() - t) / 1e6);
    }

    static double percentile(List<Double> sorted, double p) { return sorted.isEmpty() ? -1 : sorted.get((int) Math.min(sorted.size() - 1, p * sorted.size())); }

    static void sleepUntil(long start, long ms) {
        long left = start + ms * 1_000_000 - System.nanoTime();
        try { if (left > 0) Thread.sleep(java.time.Duration.ofNanos(left)); } catch (InterruptedException e) { throw new IllegalStateException(e); }
    }
}
