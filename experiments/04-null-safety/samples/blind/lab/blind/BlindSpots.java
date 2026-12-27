package lab.blind;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import lab.vendor.CarrierNames;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Everything here passes the check. */
public class BlindSpots {
    public record Passenger(String name, @Nullable String phone) {}

    public record Guarded(String name, @Nullable String phone) {
        public Guarded { Objects.requireNonNull(name, "name"); }
    }

    private @Nullable String note = "window seat";

    int noteLength() {
        if (note == null) return 0;
        clearNote();
        return note.length();
    }

    void clearNote() { note = null; }

    static int vendor() { return new CarrierNames().of("ZZ").length(); }

    static int freshArray() {
        String[] names = new String[2];
        return names[0].length();
    }

    static Passenger reflective() throws Exception {
        return Passenger.class.getDeclaredConstructor(String.class, String.class).newInstance(null, "1");
    }

    public static Map<String, Callable<Object>> calls() {
        var json = JsonMapper.shared();
        var strict = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
        var noName = "{\"phone\":\"1\"}";
        var noPhone = "{\"name\":\"Li\"}";
        var calls = new LinkedHashMap<String, Callable<Object>>();
        calls.put("Jackson, JSON without name", () -> json.readValue(noName, Passenger.class));
        calls.put("Jackson, then name().length()", () -> json.readValue(noName, Passenger.class).name().length());
        calls.put("reflection passes null", () -> reflective());
        calls.put("reflection, then name().length()", () -> reflective().name().length());
        calls.put("library without annotations", () -> vendor());
        calls.put("element of new String[2]", () -> freshArray());
        calls.put("checked, then cleared by another method", () -> new BlindSpots().noteLength());
        calls.put("remedy: requireNonNull in the constructor", () -> json.readValue(noName, Guarded.class));
        calls.put("remedy: FAIL_ON_NULL_CREATOR_PROPERTIES, no name", () -> strict.readValue(noName, Passenger.class));
        calls.put("  same switch, only the @Nullable phone missing", () -> strict.readValue(noPhone, Passenger.class));
        return calls;
    }
}
