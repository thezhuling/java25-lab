package lab.faults;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntSupplier;

/** One fault under a steady load: searches keep coming at the same rate, whether or not the earlier ones are answered. */
class Episode {
    static final int RATE = 60, BEFORE = 500, IN_TIME = 3900;

    /** When a search arrived, counted from the start of the fault, and what came back. */
    record Seen(long at, long ms, int status, Map<String, String> states, Map<String, Long> times) {
        boolean ok(String name) { return "OK".equals(states.get(name)); }
        boolean complete() { return ok("alpha") && ok("beta") && ok("gamma"); }
    }

    record Result(List<Seen> all, int during, int broken, int[] requests, int abandoned, int working, String signals, Map<String, Integer> threads, String slots) {
        List<Seen> hit() { return all.stream().filter(s -> s.at >= 0 && s.at < during).toList(); }
        /** Those who arrived in the last second of the fault: most of their 3.5 s lie after it. */
        List<Seen> last() { return between(during - 1000, during); }
        /** Those whose 3.5 s ended just before the fault did. Only they show what a fault that lasts does. */
        List<Seen> whole() { return between(during - 4500, during - 3500); }
        List<Seen> settled() { return during < 4500 ? hit() : whole(); }
        private List<Seen> between(int from, int to) { return all.stream().filter(s -> s.at >= Math.max(0, from) && s.at < to).toList(); }
        static double percent(List<Seen> of, java.util.function.Predicate<Seen> good) { return 100.0 * of.stream().filter(good).count() / of.size(); }
        long max() { return all.stream().mapToLong(Seen::ms).max().orElseThrow(); }
        long median() { return median(settled(), Seen::ms); }
        long median(String name) { return median(settled().stream().filter(s -> s.times.containsKey(name)).toList(), s -> s.times.get(name)); }
        static long median(List<Seen> of, java.util.function.ToLongFunction<Seen> value) { return of.stream().mapToLong(value).sorted().skip(of.size() / 2).findFirst().orElse(-1); }
        long rejected() { return all.stream().filter(s -> s.status != 200).count(); }
        /** Requests that left the service for this supplier, for each search that came in during the fault. */
        double requests(int supplier) { return (double) requests[supplier] / hit().size(); }

        /** End of the fault to the first of five windows of 100 ms in which 95% of the arriving searches are complete within a second. -1: not seen. */
        long recovery() {
            int good = 0;
            for (long from = during; from < all.getLast().at - 100; from += 100) {
                long f = from;
                var window = all.stream().filter(s -> s.at >= f && s.at < f + 100).toList();
                if (window.isEmpty()) continue;
                good = percent(window, s -> s.complete() && s.ms < 1000) >= 95 ? good + 1 : 0;
                if (good == 5) return from - 400 - during;
            }
            return -1;
        }
    }

    /**
     * @param burst  this many searches at once just before, so that every supplier has idle connections
     * @param start  switches the fault on, returns how many connections it broke
     */
    static Result run(Proc service, Supplier[] suppliers, int burst, IntSupplier start, int during, int after, boolean look) throws Exception {
        var seen = new ArrayList<Future<Seen>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            service.get("/signals");
            if (burst > 0) {        // only the connections of this service are to be broken
                for (var s : suppliers) s.closeOpen();
                Thread.sleep(200);
            }
            for (int i = 0; i < burst; i++) executor.submit(() -> search(service, 0));
            if (burst > 0) Thread.sleep(400);
            long begin = System.nanoTime();
            int n = (BEFORE + during + after) * RATE / 1000, broken = 0, abandoned = 0, working = 0;
            boolean on = false, off = false;
            var counted = new int[3];
            String signals = "", slots = "";
            Future<Map<String, Integer>> threads = null;
            for (int i = 0; i < n; i++) {
                long at = i * 1000L / RATE - BEFORE;
                Supplier.sleep(at + BEFORE - (System.nanoTime() - begin) / 1_000_000);
                if (!on && at >= 0) {
                    on = true;
                    for (int s = 0; s < 3; s++) counted[s] = suppliers[s].requests.get();
                    broken = start.getAsInt();
                }
                if (look && threads == null && at >= during - 500) { threads = executor.submit(service::threads); slots = service.get("/slots").body(); }
                if (!off && at >= during) {
                    off = true;
                    for (int s = 0; s < 3; s++) counted[s] = suppliers[s].requests.get() - counted[s];
                    abandoned = suppliers[1].abandoned();
                    working = suppliers[1].working();
                    for (var s : suppliers) s.heal();
                    if (look) signals = service.get("/signals").body();
                }
                seen.add(executor.submit(() -> search(service, at)));
            }
            var all = new ArrayList<Seen>();
            for (var f : seen) all.add(f.get());
            return new Result(all, during, broken, counted, abandoned, working, signals, threads == null ? Map.of() : threads.get(), slots);
        }
    }

    static Seen search(Proc service, long at) throws Exception {
        long t = System.nanoTime();
        var r = service.get("/search");
        long ms = (System.nanoTime() - t) / 1_000_000;
        var states = new java.util.TreeMap<String, String>();
        var times = new java.util.TreeMap<String, Long>();
        if (r.statusCode() == 200) for (var line : r.body().split("\n")) {
            var words = line.split("[=,]", 4);
            states.put(words[0], words[1]);
            times.put(words[0], Long.valueOf(words[2]));
        }
        return new Seen(at, ms, r.statusCode(), states, times);
    }

    /** Many searches in the same moment, and nothing else. */
    static List<Seen> burst(Proc service, int searches) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var all = new ArrayList<Seen>();
            java.util.concurrent.Callable<Seen> one = () -> search(service, 0);
            for (var f : executor.invokeAll(java.util.Collections.nCopies(searches, one))) all.add(f.get());
            return all;
        }
    }

    static String range(double[] values, String format) {
        var s = Arrays.stream(values).sorted().toArray();
        var lo = String.format(format, s[0]);
        var hi = String.format(format, s[s.length - 1]);
        return lo.equals(hi) ? lo : lo + ".." + hi;
    }
}
