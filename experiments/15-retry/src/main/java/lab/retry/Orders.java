package lab.retry;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.resilience.annotation.Retryable;

/** Retrying something that writes. The order is stored, only the answer comes too late. */
class Orders {
    /** The other side. */
    static final List<String> ROWS = new CopyOnWriteArrayList<>();
    static final ConcurrentHashMap<String, String> KEYS = new ConcurrentHashMap<>();

    static String store(String key, String what) throws InterruptedException {
        String id = key == null ? insert(what) : KEYS.computeIfAbsent(key, _ -> insert(what));
        Thread.sleep(200);
        return id;
    }

    static String insert(String what) { ROWS.add(what); return "order-" + ROWS.size(); }

    static class Client {
        @Retryable(maxRetries = 3, delay = 10)
        public String place(String key, String what) throws Exception {
            var answer = CompletableFuture.supplyAsync(() -> {
                try { return store(key, what); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            });
            return answer.get(100, TimeUnit.MILLISECONDS);
        }
    }

    @Configuration
    @EnableResilientMethods
    static class App {
        @Bean Client client() { return new Client(); }
    }

    static void run() throws Exception {
        Retry.section("4 retrying a write: stored at once, answered after 200 ms, the client waits 100 ms");
        try (var context = new AnnotationConfigApplicationContext(App.class)) {
            var client = context.getBean(Client.class);
            place(client, null, "no key         ");
            place(client, UUID.randomUUID().toString(), "idempotency key");
        }
    }

    static void place(Client client, String key, String name) throws Exception {
        ROWS.clear();
        String seen;
        try { seen = client.place(key, "HKG-TPE"); } catch (TimeoutException e) { seen = "TimeoutException"; }
        Thread.sleep(300);
        System.out.printf("P9 one order, %s the caller sees %s, rows stored: %d%n", name, seen, ROWS.size());
    }
}
