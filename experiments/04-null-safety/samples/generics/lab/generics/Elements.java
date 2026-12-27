package lab.generics;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;

public class Elements {
    static int byGet(List<@Nullable String> names) {
        return names.get(1).length();
    }

    static int byLoop(List<@Nullable String> names) {
        int n = 0;
        for (String s : names) n += s.length();
        return n;
    }

    static int ofArray(@Nullable String[] names) {
        return names[1].length();
    }

    public static Map<String, Callable<Object>> calls() {
        return new java.util.TreeMap<>(Map.of(
                "list.get(1).length()", () -> byGet(Arrays.asList("a", null)),
                "for (String s : list) s.length()", () -> byLoop(Arrays.asList("a", null)),
                "array[1].length()", () -> ofArray(new String[] {"a", null})));
    }
}
