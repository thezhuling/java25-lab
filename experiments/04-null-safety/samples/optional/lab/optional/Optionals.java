package lab.optional;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

public class Optionals {
    static Optional<String> find(String id) {
        return "1".equals(id) ? Optional.of("XA1") : Optional.empty();
    }

    static String unchecked(String id) {
        return find(id).get();
    }

    static Optional<String> nullOptional() {
        return null;
    }

    public static Map<String, Callable<Object>> calls() {
        return new java.util.TreeMap<>(Map.of(
                "find(\"2\").get()", () -> unchecked("2"),
                "nullOptional().isPresent()", () -> nullOptional().isPresent()));
    }
}
