package lab.jfr.child;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Calls the business code and keeps its own books with nanoTime. With "serve" it goes on until stdin is closed. */
public class Calls {
    static final Map<String, long[]> BOOKS = new LinkedHashMap<>();   // calls, total ns, max ns
    static int sink;

    public static void main(String[] args) throws Exception {
        var shop = new Shop();
        var audit = new Audit();
        if (args[0].equals("serve")) {
            serve(shop);
            return;
        }
        int n = Integer.parseInt(args[0]);
        for (int i = 1; i <= n; i++) {
            timed("search", shop::search, i);
            timed("price", shop::price, i);
            timed("reserve", shop::reserve, i);
            audit.write(i);
            audit.flush(i);
        }
        timed("growing", shop::growing, 10);
        timed("growing", shop::growing, 20);
        BOOKS.forEach((k, v) -> System.out.println("R " + k + " " + v[0] + " " + v[1] / v[0] + " " + v[2]));
    }

    static void timed(String name, IntUnaryOperator call, int arg) {
        long t = System.nanoTime();
        try {
            sink += call.applyAsInt(arg);
        } catch (IllegalStateException expected) {
            sink++;
        } finally {
            long ns = System.nanoTime() - t;
            long[] b = BOOKS.computeIfAbsent(name, k -> new long[3]);
            b[0]++;
            b[1] += ns;
            b[2] = Math.max(b[2], ns);
        }
    }

    /** Answers every line on stdin with the number of calls so far. */
    static void serve(Shop shop) throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicLong();
        var t = new Thread(() -> {
            while (true) {
                shop.search(1);
                calls.incrementAndGet();
            }
        }, "business");
        t.setDaemon(true);
        t.start();
        System.out.println("R ready");
        while (true) {
            int c = System.in.read();
            if (c < 0) return;
            if (c == '\n') System.out.println("R " + calls.get());
        }
    }
}
