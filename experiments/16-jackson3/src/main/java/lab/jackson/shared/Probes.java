package lab.jackson.shared;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One mapper at a time is asked the same questions. */
public class Probes {
    public interface Json {
        String write(Object value) throws Exception;
        <T> T read(String json, Class<T> type) throws Exception;
        Object toTree(Object value);
        /** An empty JSON object, then put("price", price). */
        Object putInTree(BigDecimal price);
    }

    private interface Call { String run(Json json) throws Exception; }

    private static final Map<String, Call> ALL = new LinkedHashMap<>();

    private static void write(String id, Object value) { ALL.put(id, json -> json.write(value)); }

    private static void read(String id, String text, Class<?> type) { ALL.put(id, json -> Text.describe(json.read(text, type))); }

    static {
        LocalDateTime time = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
        Date date = Date.from(Instant.parse("2026-01-02T03:04:05Z"));
        write("property order", new Models.Order());
        write("order, @JsonPropertyOrder", new Models.Ordered());
        write("order, two constructors", new Models.BothConstructors("z", 1, "a"));
        write("LocalDateTime", time);
        write("LocalDate", LocalDate.of(2026, 1, 2));
        write("Instant", Instant.parse("2026-01-02T03:04:05Z"));
        write("OffsetDateTime +08:00", OffsetDateTime.parse("2026-01-02T03:04:05+08:00"));
        write("Duration", Duration.ofSeconds(90));
        write("java.util.Date", date);
        write("java.sql.Timestamp", new java.sql.Timestamp(date.getTime()));
        write("java.sql.Date", java.sql.Date.valueOf("2026-01-02"));
        write("java.sql.Date, @JsonFormat", new Models.SqlDateFormatted());
        write("enum", Models.Plain.SOLD_OUT);
        write("enum with toString", Models.WithToString.OPEN);
        write("same enum as Map key", Collections.singletonMap(Models.WithToString.OPEN, 1));
        write("BigDecimal 100.00", new BigDecimal("100.00"));
        write("BigDecimal 1E+3", new BigDecimal("1E+3"));
        ALL.put("100.00 put into a tree", json -> json.write(json.putInTree(new BigDecimal("100.00"))));
        ALL.put("100.00 through valueToTree", json -> json.write(json.toTree(new Models.Price())));
        write("double 1.0E10", 1.0E10);
        write("Optional", new Models.Maybe());
        write("empty bean", new Models.Empty());
        Map<String, Integer> linked = new LinkedHashMap<>(), hash = new HashMap<>();
        for (String k : List.of("zeta", "alpha", "middle")) { linked.put(k, 1); hash.put(k, 1); }
        write("LinkedHashMap keys", linked);
        write("HashMap keys", hash);
        write("non ASCII, slash, <", "\u822a\u73ed/<b>");
        Models.Phone phone = new Models.Phone();
        phone.setIPhone("x");
        write("Lombok getter of iPhone", phone);
        Models.PhoneNamed named = new Models.PhoneNamed();
        named.setIPhone("x");
        write("iPhone, @JsonProperty", named);
        write("old @JsonSerialize", new Models.LongAsText());

        read("unknown field", "{\"n\":1,\"x\":1}", Models.Numbers.class);
        read("null for int", "{\"n\":null}", Models.Numbers.class);
        read("missing int", "{}", Models.Numbers.class);
        read("missing int, two constructors", "{\"zeta\":\"z\"}", Models.BothConstructors.class);
        read("all-args constructor only", "{\"zeta\":\"z\",\"count\":1}", Models.AllArgsOnly.class);
        read("\"\" for int", "{\"n\":\"\"}", Models.Numbers.class);
        read("text after the value", "{\"n\":1} {}", Models.Numbers.class);
        read("enum by name()", "\"OPEN\"", Models.WithToString.class);
        read("enum by toString()", "\"open for sale\"", Models.WithToString.class);
        read("{\"iphone\"}", "{\"iphone\":\"x\"}", Models.Phone.class);
        read("{\"iPhone\"}", "{\"iPhone\":\"x\"}", Models.Phone.class);
        read("{\"iphone\"}, @JsonProperty", "{\"iphone\":\"x\"}", Models.PhoneNamed.class);
        read("{\"iPhone\"}, @JsonAlias", "{\"iPhone\":\"x\"}", Models.PhoneNamed.class);
        read("list without setter", "{\"items\":[\"x\"]}", Models.GetterOnly.class);
        ALL.put("600 nested arrays", json -> {
            json.read("[".repeat(600) + "]".repeat(600), Object.class);
            return "read";
        });
        read("Date from 03:04:05+00:00", "\"2026-01-02T03:04:05.000+00:00\"", Date.class);
        read("Date from 03:04:05Z", "\"2026-01-02T03:04:05.000Z\"", Date.class);
        read("broken JSON", "{", Models.Numbers.class);
        ALL.put("sha256 of a Quote", json -> Text.sha256(json.write(Models.Quote.sample())).substring(0, 12));
    }

    /** Lines "json, column, probe, result". An exception is a result too. */
    public static void run(String column, Json json, String... only) {
        for (String id : only.length > 0 ? List.of(only) : ALL.keySet()) {
            String result;
            try {
                result = ALL.get(id).run(json);
            } catch (Throwable e) {
                result = "! " + e.getClass().getSimpleName();
            }
            Text.emit("json", column, id, result);
        }
    }

}
