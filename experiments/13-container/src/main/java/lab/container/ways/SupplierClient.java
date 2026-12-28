package lab.container.ways;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/** Has a shutdown method, but is not AutoCloseable. */
public class SupplierClient {
    public static final AtomicInteger SHUTDOWNS = new AtomicInteger();
    private final String name;
    private final String url;
    private final Duration timeout;

    public SupplierClient(String name, String url, Duration timeout, Transport transport) {
        this.name = name;
        this.url = url;
        this.timeout = timeout;
    }

    public void shutdown() {
        SHUTDOWNS.incrementAndGet();
    }

    @Override
    public String toString() {
        return name + "(" + url + ", " + timeout.toMillis() + " ms)";
    }
}
