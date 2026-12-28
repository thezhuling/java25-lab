package lab.pools;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/** A supplier with a fixed capacity: SLOTS calls at a time, QUEUE more may wait, the rest is refused at once. */
class Downstream {
    static final int SLOTS = 40, QUEUE = 60, SERVICE_MS = 50;

    private final Semaphore slots = new Semaphore(SLOTS, true);
    private final AtomicInteger present = new AtomicInteger();
    final AtomicInteger max = new AtomicInteger(), ok = new AtomicInteger(), refused = new AtomicInteger();
    final Set<Long> threads = ConcurrentHashMap.newKeySet();
    volatile boolean virtual;

    void call() {
        threads.add(Thread.currentThread().threadId());
        virtual = Thread.currentThread().isVirtual();
        int n = present.incrementAndGet();
        max.accumulateAndGet(n, Math::max);
        try {
            if (n > SLOTS + QUEUE) {
                refused.incrementAndGet();
                throw new IllegalStateException("503");
            }
            slots.acquire();
            try { Thread.sleep(SERVICE_MS); } finally { slots.release(); }
            ok.incrementAndGet();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        } finally {
            present.decrementAndGet();
        }
    }
}
