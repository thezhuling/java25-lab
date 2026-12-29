package lab.container.ways;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/** One entry below suppliers.<name>. Shared by the three ways that loop. */
public record Settings(String url, Duration timeout) {
  public static Map<String, Settings> all(Environment env) {
    return new TreeMap<>(
        Binder.get(env)
            .bind("suppliers", Bindable.mapOf(String.class, Settings.class))
            .orElse(Map.of()));
  }
}
