package lab.retry;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A supplier with a fixed capacity: SLOTS requests at a time, SERVICE_MS each, a limited queue, the rest is refused.
 * The client gives up after TIMEOUT_MS. The supplier does not notice and still does the work, as a real one would.
 */
class Supplier {
    static final int SLOTS = 40, SERVICE_MS = 50, TIMEOUT_MS = 250, PER_SECOND = SLOTS * 1000 / SERVICE_MS;
    static final int BUCKET_MS = 100;

    static class Failed extends RuntimeException {
        Failed(String message) { super(message, null, false, false); }
    }

    private final int queue;
    private final LinkedBlockingQueue<CompletableFuture<Void>> waiting = new LinkedBlockingQueue<>();
    private final AtomicInteger present = new AtomicInteger();
    private final long start = System.nanoTime();
    private volatile CompletableFuture<Void> frozen = CompletableFuture.completedFuture(null);
    final AtomicInteger received = new AtomicInteger();
    final AtomicInteger[] perBucket = new AtomicInteger[400];

    Supplier(int queue) {
        this.queue = queue;
        for (int i = 0; i < perBucket.length; i++) perBucket[i] = new AtomicInteger();
        for (int i = 0; i < SLOTS; i++) Thread.ofVirtual().start(this::serve);
    }

    void freeze() { frozen = new CompletableFuture<>(); }
    void thaw() { frozen.complete(null); }

    private void serve() {
        try {
            while (true) {
                var request = waiting.take();
                frozen.join();
                Thread.sleep(SERVICE_MS);
                present.decrementAndGet();
                request.complete(null);
            }
        } catch (InterruptedException e) { /* the JVM ends anyway */ }
    }

    /** The client side of one request. */
    void request() {
        received.incrementAndGet();
        perBucket[(int) Math.min(perBucket.length - 1, (System.nanoTime() - start) / 1_000_000 / BUCKET_MS)].incrementAndGet();
        if (present.incrementAndGet() > SLOTS + queue) {
            present.decrementAndGet();
            throw new Failed("refused");
        }
        var answer = new CompletableFuture<Void>();
        waiting.add(answer);
        try {
            answer.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new Failed("timeout");
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }
}
