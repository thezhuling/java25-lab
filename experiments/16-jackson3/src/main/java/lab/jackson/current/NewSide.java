package lab.jackson.current;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import lab.jackson.old.OldSide;
import lab.jackson.shared.ByHand;
import lab.jackson.shared.Probes;
import lab.jackson.shared.RedisCases;
import lab.jackson.shared.Text;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.jsontype.PolymorphicTypeValidator;

/** Runs on JDK 25 with the jars of Boot 4.2.1. */
public class NewSide {
  static final String USE_2_DEFAULTS = "--spring.jackson.use-jackson2-defaults=true";

  /**
   * LaissezFaireSubTypeValidator of the old snippet is no longer public, Jackson 3 wants to know
   * what may be created.
   */
  static final PolymorphicTypeValidator ALLOWED =
      BasicPolymorphicTypeValidator.builder()
          .allowIfSubType("lab.jackson.")
          .allowIfSubType("java.util.")
          .allowIfSubType("java.math.")
          .allowIfSubType("java.time.")
          .build();

  record Fare(String zeta, int count, String alpha) {}

  /**
   * One property per difference: is it the default that changed, and does this switch bring the old
   * result back?
   */
  static final Map<String, List<String>> FIXES = new LinkedHashMap<>();

  static {
    FIXES.put(
        "mapper.sort-properties-alphabetically=false",
        List.of("property order", "sha256 of a Quote", "order, two constructors"));
    FIXES.put(
        "mapper.detect-parameter-names=false",
        List.of(
            "order, two constructors",
            "missing int, two constructors",
            "all-args constructor only"));
    FIXES.put(
        "mapper.fix-field-name-upper-case-prefix=false",
        List.of("Lombok getter of iPhone", "{\"iphone\"}"));
    FIXES.put("mapper.use-getters-as-setters=true", List.of("list without setter"));
    FIXES.put(
        "datatype.datetime.write-utc-as-offset=true",
        List.of("java.util.Date", "java.sql.Timestamp", "java.sql.Date"));
    FIXES.put(
        "datatype.enum.write-enums-using-to-string=false",
        List.of("enum with toString", "same enum as Map key"));
    FIXES.put(
        "datatype.enum.read-enums-using-to-string=false",
        List.of("enum by name()", "enum by toString()"));
    FIXES.put(
        "datatype.json-node.strip-trailing-bigdecimal-zeroes=true",
        List.of("100.00 put into a tree", "100.00 through valueToTree"));
    FIXES.put("serialization.fail-on-empty-beans=true", List.of("empty bean"));
    FIXES.put(
        "deserialization.fail-on-null-for-primitives=false",
        List.of("null for int", "missing int, two constructors"));
    FIXES.put("deserialization.fail-on-trailing-tokens=false", List.of("text after the value"));
    FIXES.put("factory.constraints.read.max-nesting-depth=1000", List.of("600 nested arrays"));
    // both switches: the flag turns the detection of parameter names off, this turns it on again
    FIXES.put(
        "use-jackson2-defaults=true --spring.jackson.mapper.detect-parameter-names=true",
        List.of("all-args constructor only", "missing int, two constructors"));
  }

  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "json" -> json();
      case "write" -> {
        try (var plain = boot();
            var flag = boot(USE_2_DEFAULTS)) {
          RedisCases.write(
              "new",
              Integer.parseInt(args[1]),
              payloads(),
              serializers(plain.getBean(JsonMapper.class), flag.getBean(JsonMapper.class)));
        }
      }
      case "read" -> {
        try (var plain = boot();
            var flag = boot(USE_2_DEFAULTS)) {
          var pairs = new LinkedHashMap<String, List<String>>();
          pairs.put(
              "old:generic2",
              List.of("generic3", "generic3 typed", "generic3 typed, 2 defaults", "generic2"));
          pairs.put("old:typed2", List.of("typed3", "typed3, 2 defaults", "typed2"));
          pairs.put("old:snippet2", List.of("snippet3", "generic3 typed"));
          pairs.put("old:jdk", List.of("jdk"));
          pairs.put("old:string", List.of("string", "string, 2 defaults"));
          for (var own :
              List.of("generic3", "generic3 typed", "typed3", "snippet3", "jdk", "string"))
            pairs.put("new:" + own, List.of(own));
          RedisCases.read(
              "new",
              Integer.parseInt(args[1]),
              payloads(),
              serializers(plain.getBean(JsonMapper.class), flag.getBean(JsonMapper.class)),
              pairs);
        }
      }
      default -> throw new IllegalArgumentException(args[0]);
    }
  }

  static void json() throws Exception {
    try (var plain = boot();
        var flag = boot(USE_2_DEFAULTS)) {
      var injected = plain.getBean(JsonMapper.class);
      Text.emit(
          "versions",
          System.getProperty("java.version"),
          SpringApplication.class.getPackage().getImplementationVersion(),
          injected.version().toString(),
          RedisSerializer.class.getPackage().getImplementationVersion());
      var columns = new LinkedHashMap<String, JsonMapper>();
      columns.put("4.2 injected", injected);
      columns.put("4.2 injected + flag", flag.getBean(JsonMapper.class));
      columns.put("3.x new", JsonMapper.builder().build());
      columns.put("3.x new, 2 defaults", JsonMapper.builderWithJackson2Defaults().build());
      for (var column : columns.entrySet()) {
        Probes.run(column.getKey(), json(column.getValue()));
        Text.emit(
            "json",
            column.getKey(),
            "order of a record",
            column.getValue().writeValueAsString(new Fare("z", 1, "a")));
      }
    }
    for (var fix : FIXES.entrySet())
      try (var context = boot(("--spring.jackson." + fix.getKey()).split(" "))) {
        Probes.run(
            "fix " + fix.getKey(),
            json(context.getBean(JsonMapper.class)),
            fix.getValue().toArray(String[]::new));
      }
  }

  static ConfigurableApplicationContext boot(String... args) throws ClassNotFoundException {
    return OldSide.boot(JacksonAutoConfiguration.class.getName(), args);
  }

  static Probes.Json json(JsonMapper mapper) {
    return new Probes.Json() {
      @Override
      public String write(Object value) {
        return mapper.writeValueAsString(value);
      }

      @Override
      public <T> T read(String json, Class<T> type) {
        return mapper.readValue(json, type);
      }

      @Override
      public Object toTree(Object value) {
        return mapper.valueToTree(value);
      }

      @Override
      public Object putInTree(BigDecimal price) {
        return mapper.createObjectNode().put("price", price);
      }
    };
  }

  static Map<String, Object> payloads() {
    return RedisCases.payloads(Stream.of("a", "b").toList());
  }

  /** The old names are deprecated for removal and still work, with Jackson 2 on the classpath. */
  @SuppressWarnings({"deprecation", "removal"})
  static Map<String, Function<Class<?>, RedisSerializer<?>>> serializers(
      JsonMapper injected, JsonMapper flag) {
    var all = new LinkedHashMap<String, Function<Class<?>, RedisSerializer<?>>>();
    all.put("generic3", _ -> GenericJacksonJsonRedisSerializer.builder().build());
    all.put(
        "generic3 typed",
        _ -> GenericJacksonJsonRedisSerializer.builder().enableUnsafeDefaultTyping().build());
    all.put(
        "generic3 typed, 2 defaults",
        _ ->
            GenericJacksonJsonRedisSerializer.builder(JsonMapper::builderWithJackson2Defaults)
                .enableUnsafeDefaultTyping()
                .build());
    all.put("generic2", _ -> new GenericJackson2JsonRedisSerializer());
    all.put("typed3", type -> new JacksonJsonRedisSerializer<>(type));
    all.put(
        "typed3, 2 defaults",
        type ->
            new JacksonJsonRedisSerializer<>(
                JsonMapper.builderWithJackson2Defaults().build(), type));
    all.put("typed2", type -> new Jackson2JsonRedisSerializer<>(type));
    all.put(
        "snippet3",
        _ ->
            new JacksonJsonRedisSerializer<>(
                JsonMapper.builder()
                    .changeDefaultVisibility(v -> v.with(JsonAutoDetect.Visibility.ANY))
                    .activateDefaultTyping(ALLOWED, DefaultTyping.NON_FINAL)
                    .build(),
                Object.class));
    all.put("jdk", _ -> new JdkSerializationRedisSerializer());
    all.put(
        "string", type -> new ByHand<>(type, injected::writeValueAsString, injected::readValue));
    all.put(
        "string, 2 defaults",
        type -> new ByHand<>(type, flag::writeValueAsString, flag::readValue));
    return all;
  }
}
