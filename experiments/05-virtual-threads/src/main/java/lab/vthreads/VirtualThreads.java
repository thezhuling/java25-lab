package lab.vthreads;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs every variant in a JVM of its own, in interleaved rounds, and prints every raw value.
 * Measure with bin/lock bin/lesson 05-virtual-threads. LAB_SMALL=1 only checks that the program works.
 */
public class VirtualThreads {
    static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));
    static final int MANY = SMALL ? 1000 : 10_000;
    static final int SOME = SMALL ? 300 : 3000;      // below the 4096 threads macOS allows one process
    static final int WAIT_MS = SMALL ? 50 : 100;
    static final int CPU_TASKS = SMALL ? 40 : 200;
    static final int LIMIT = SMALL ? 500 : 10_000;   // the small run stays away from the system limit
    static final int ROUNDS = SMALL ? 2 : 5;
    static final int SLOW_ROUNDS = SMALL ? 2 : 3;

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        System.out.printf("JDK %s, %s %s, %d cores%s%n", Runtime.version(), System.getProperty("os.name"),
                System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(),
                SMALL ? "   LAB_SMALL: functional check, the numbers mean nothing" : "");

        section("1 mount and unmount");
        story(List.of(), "mount");
        story(List.of("-Djdk.virtualThreadScheduler.parallelism=1"), "one-carrier");

        section("2 " + MANY + " tasks, each waits " + WAIT_MS + " ms");
        System.out.printf("in theory: at most 200 at once = %d ms, all at once = %d ms%n", MANY / 200 * WAIT_MS, WAIT_MS);
        var many = rounds(SLOW_ROUNDS, "ms", Map.of(
                "platform, pool of 200", time("platform", "200", MANY, "wait"),
                "virtual, pool of 200", time("virtual", "200", MANY, "wait"),
                "virtual, one per task", time("virtual", "0", MANY, "wait")));
        compare("P1 200 at once -> all at once", many, "platform, pool of 200", "virtual, one per task");
        compare("P2 thread type only, still 200 at once", many, "platform, pool of 200", "virtual, pool of 200");

        section("3 " + SOME + " tasks, each waits " + WAIT_MS + " ms, one thread per task");
        var some = rounds(ROUNDS, "ms", Map.of(
                "platform", time("platform", "0", SOME, "wait"),
                "virtual", time("virtual", "0", SOME, "wait")));
        compare("P3 thread type only", some, "platform", "virtual");

        section("4 how many platform threads can one process start");
        try {
            for (var line : new Child(List.of(), "limit", LIMIT).rest()) System.out.println("P4 " + line);
        } catch (IllegalStateException e) {
            System.out.println("P4 " + e.getMessage());   // the JVM itself may not survive the limit
        }

        section("5 threads that all wait at the same moment: what the process grows by");
        var threads = new LinkedHashMap<String, List<Double>>();
        var memory = new LinkedHashMap<String, List<Double>>();
        var heap = new LinkedHashMap<String, List<Double>>();
        var holds = List.of(new Hold("platform", SOME), new Hold("virtual", SOME), new Hold("virtual", MANY));
        for (int r = 0; r < SLOW_ROUNDS; r++) {
            for (var h : r % 2 == 0 ? holds : holds.reversed()) {
                var g = grow(h);
                threads.computeIfAbsent(h.name(), _ -> new ArrayList<>()).add(g[0]);
                memory.computeIfAbsent(h.name(), _ -> new ArrayList<>()).add(g[1]);
                heap.computeIfAbsent(h.name(), _ -> new ArrayList<>()).add(g[2]);
            }
        }
        print("P5 OS threads", threads);
        print("P6 resident memory, MB", memory);
        print("P6 live heap (part of it), MB", heap);
        compare("P6 thread type only", memory, holds.get(0).name(), holds.get(1).name());

        section("6 " + CPU_TASKS + " tasks of pure computation, one thread per task");
        var cpu = rounds(ROUNDS, "ms", Map.of(
                "platform", time("platform", "0", CPU_TASKS, "cpu"),
                "virtual", time("virtual", "0", CPU_TASKS, "cpu")));
        compare("P7 thread type only", cpu, "platform", "virtual");

        System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
    }

    // --- measuring

    static Object[] time(String type, String pool, int tasks, String work) {
        return new Object[] {"time", type, pool, tasks, work, WAIT_MS};
    }

    /** A B C, C B A, A B C ... each time in a new JVM. */
    static Map<String, List<Double>> rounds(int rounds, String unit, Map<String, Object[]> variants) throws Exception {
        var names = variants.keySet().stream().sorted().toList();
        var out = new LinkedHashMap<String, List<Double>>();
        names.forEach(n -> out.put(n, new ArrayList<>()));
        for (int r = 0; r < rounds; r++) {
            for (var n : r % 2 == 0 ? names : names.reversed()) {
                for (var line : new Child(List.of(), variants.get(n)).rest()) {
                    if (line.startsWith("ms ")) out.get(n).add(Double.parseDouble(line.substring(3)));
                    else if (r == 0) System.out.println(line + "  (" + n + ")");
                }
            }
        }
        print(unit, out);
        return out;
    }

    static void print(String unit, Map<String, List<Double>> values) {
        values.forEach((name, v) -> System.out.printf("%-30s %-24s median %8.1f   range %8.1f .. %-8.1f raw %s%n",
                unit, name, median(v), v.stream().min(Double::compare).orElseThrow(), v.stream().max(Double::compare).orElseThrow(), v));
    }

    static void compare(String what, Map<String, List<Double>> values, String a, String b) {
        List<Double> x = values.get(a).stream().sorted().toList(), y = values.get(b).stream().sorted().toList();
        boolean overlap = x.getFirst() <= y.getLast() && y.getFirst() <= x.getLast();
        System.out.printf("%s: %s%n", what, overlap ? "ranges overlap, no difference"
                : "%s / %s = %.2f".formatted(a, b, median(x) / median(y)));
    }

    static double median(List<Double> v) {
        var s = v.stream().sorted().toList();
        int m = s.size() / 2;
        return s.size() % 2 == 1 ? s.get(m) : (s.get(m - 1) + s.get(m)) / 2;
    }

    record Hold(String type, int count) {
        String name() { return count + " " + type; }
    }

    /** OS threads, resident MB and live heap MB that the waiting threads add. Looked at from outside, so ps is not counted. */
    static double[] grow(Hold h) throws Exception {
        var c = new Child(List.of(), "hold", h.type(), h.count());
        double heap0 = Double.parseDouble(c.next());
        double threads0 = osThreads(c.pid()), rss0 = rssMb(c.pid());
        c.go();
        double heap1 = Double.parseDouble(c.next());
        double threads1 = osThreads(c.pid()), rss1 = rssMb(c.pid());
        c.go();
        c.rest();
        return new double[] {threads1 - threads0, round(rss1 - rss0), round(heap1 - heap0)};
    }

    static double round(double d) { return Math.round(d * 10) / 10.0; }

    static double rssMb(long pid) throws Exception { return Double.parseDouble(run("ps", "-o", "rss=", "-p", "" + pid).getFirst().trim()) / 1024; }

    static int osThreads(long pid) throws Exception {
        var linux = new File("/proc/" + pid + "/task").list();
        return linux != null ? linux.length : run("ps", "-M", "-p", "" + pid).size() - 1;   // one header line
    }

    static List<String> run(String... cmd) throws Exception {
        var p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try (var r = p.inputReader()) { return r.readAllLines(); }
    }

    static void story(List<String> jvm, String mode) throws Exception { new Child(jvm, mode).rest().forEach(System.out::println); }

    static void section(String s) { System.out.println("\n== " + s); }

    /** A JVM running {@link Task}. Only lines starting with "R " are results, the JVM prints its own warnings to stdout. */
    static class Child {
        private final Process p;
        private final BufferedReader out;
        private final List<String> noise = new ArrayList<>();

        Child(List<String> jvm, Object... args) throws IOException {
            var cmd = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-Xms256m", "-Xmx1g"));
            cmd.addAll(jvm);
            cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), Task.class.getName()));
            Arrays.stream(args).map(String::valueOf).forEach(cmd::add);
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.onExit().orTimeout(60, TimeUnit.SECONDS).exceptionally(_ -> p.destroyForcibly());
            out = p.inputReader();
        }

        long pid() { return p.pid(); }

        void go() throws IOException { p.outputWriter().write("\n"); p.outputWriter().flush(); }

        /** The next result, or null at the end. */
        String next() throws IOException {
            for (String line; (line = out.readLine()) != null; noise.add(line)) if (line.startsWith("R ")) return line.substring(2);
            return null;
        }

        List<String> rest() throws Exception {
            var lines = new ArrayList<String>();
            for (String line; (line = next()) != null; ) lines.add(line);
            if (p.waitFor() != 0) throw new IllegalStateException("child failed: " + String.join("\n", noise));
            return lines;
        }
    }
}
