package lab.observability;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** One throwaway Jaeger on random ports of 127.0.0.1. Removed on close, on Ctrl-C, and at the next start if a kill -9 left it behind. */
class Jaeger implements AutoCloseable {
    static final String NAME = "lab17-jaeger", IMAGE = "jaegertracing/jaeger:2.23.0";
    private final HttpClient http = HttpClient.newHttpClient();
    private final Thread hook = new Thread(Jaeger::remove);
    final String otlp, query;

    Jaeger() throws Exception {
        remove();
        Runtime.getRuntime().addShutdownHook(hook);
        docker("run", "-d", "--name", NAME, "--memory", "512m", "-p", "127.0.0.1::4318", "-p", "127.0.0.1::16686", IMAGE);
        otlp = "http://" + docker("port", NAME, "4318/tcp") + "/v1/traces";
        query = "http://" + docker("port", NAME, "16686/tcp");
        for (int i = 0; i < 150; i++) {
            if (get("/api/v3/services") != null) return;
            Thread.sleep(200);
        }
        throw new IllegalStateException("Jaeger did not answer within 30 s");
    }

    /** Waits until the trace has the expected number of spans, spans may arrive in several batches. */
    List<Span> trace(String id, int atLeast) throws Exception {
        List<Span> spans = List.of();
        for (int i = 0; i < 50; i++) {
            var body = get("/api/v3/traces/" + id);
            spans = body == null ? List.of() : Span.parse(JsonMapper.shared().readTree(body));
            if (spans.size() >= atLeast) break;
            Thread.sleep(200);
        }
        return spans;
    }

    /** Null unless the answer is 200. */
    private String get(String path) throws InterruptedException {
        try {
            var r = http.send(HttpRequest.newBuilder(URI.create(query + path)).build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 ? r.body() : null;
        } catch (IOException e) {
            return null;
        }
    }

    static String docker(String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        var p = new ProcessBuilder(command).redirectErrorStream(true).start();
        var out = new String(p.getInputStream().readAllBytes()).strip();
        if (p.waitFor() != 0) throw new IllegalStateException(String.join(" ", command) + ": " + out);
        return out;
    }

    private static void remove() {
        try {
            docker("rm", "-f", "-v", NAME); // -v: the image declares a volume
        } catch (Exception e) {
            // nothing to remove
        }
    }

    @Override public void close() {
        remove();
        Runtime.getRuntime().removeShutdownHook(hook);
    }
}
