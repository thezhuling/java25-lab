package lab.jackson.old;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lab.jackson.shared.ByHand;
import lab.jackson.shared.Models;
import lab.jackson.shared.Probes;
import lab.jackson.shared.RedisCases;
import lab.jackson.shared.Text;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;

/** Runs on JDK 11 with the jars of Boot 2.7.18. */
@SuppressWarnings({"deprecation", "removal"})
public class OldSide {
    public static void main(String[] args) throws Exception {
        try (ConfigurableApplicationContext context = boot("org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration")) {
            ObjectMapper injected = context.getBean(ObjectMapper.class);
            switch (args[0]) {
                case "json":
                    Text.emit("versions", System.getProperty("java.version"), SpringApplication.class.getPackage().getImplementationVersion(), injected.version().toString(),
                            RedisSerializer.class.getPackage().getImplementationVersion());
                    Probes.run("2.7 injected", json(injected));
                    Probes.run("2.x new", json(new ObjectMapper()));
                    Probes.run("2.x new + modules", json(new ObjectMapper().findAndRegisterModules()));
                    break;
                case "write":
                    RedisCases.write("old", Integer.parseInt(args[1]), payloads(), serializers(injected));
                    break;
                case "read":
                    Map<String, List<String>> pairs = new LinkedHashMap<>();
                    for (String own : serializers(injected).keySet()) pairs.put("old:" + own, List.of(own));
                    for (String w : List.of("generic3", "generic3 typed", "generic3 typed, 2 defaults", "generic2")) pairs.put("new:" + w, List.of("generic2"));
                    for (String w : List.of("typed3", "typed3, 2 defaults", "typed2")) pairs.put("new:" + w, List.of("typed2"));
                    pairs.put("new:snippet3", List.of("snippet2"));
                    pairs.put("new:jdk", List.of("jdk"));
                    pairs.put("new:string", List.of("string"));
                    pairs.put("new:string, 2 defaults", List.of("string"));
                    RedisCases.read("old", Integer.parseInt(args[1]), payloads(), serializers(injected), pairs);
                    break;
                case "sign":
                    // the exercise: the text the old service signs
                    for (int i = 1; i < args.length; i++) {
                        String text = injected.writeValueAsString(injected.readValue(args[i], Models.Offer.class));
                        Text.emit("signed", text, Text.sha256(text));
                    }
                    break;
                default: throw new IllegalArgumentException(args[0]);
            }
        }
    }

    /** The auto-configuration alone is the application. */
    public static ConfigurableApplicationContext boot(String configuration, String... args) throws ClassNotFoundException {
        SpringApplication app = new SpringApplication(Class.forName(configuration));
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setDefaultProperties(Map.of("spring.main.banner-mode", "off", "logging.level.root", "error"));
        app.setLogStartupInfo(false);
        return app.run(args);
    }

    public static Probes.Json json(ObjectMapper mapper) {
        return new Probes.Json() {
            @Override public String write(Object value) throws Exception { return mapper.writeValueAsString(value); }
            @Override public <T> T read(String json, Class<T> type) throws Exception { return mapper.readValue(json, type); }
            @Override public Object toTree(Object value) { return mapper.valueToTree(value); }
            @Override public Object putInTree(BigDecimal price) { return mapper.createObjectNode().put("price", price); }
        };
    }

    static Map<String, Object> payloads() { return RedisCases.payloads(List.of("a", "b")); }

    static Map<String, Function<Class<?>, RedisSerializer<?>>> serializers(ObjectMapper injected) {
        Map<String, Function<Class<?>, RedisSerializer<?>>> all = new LinkedHashMap<>();
        all.put("generic2", type -> new GenericJackson2JsonRedisSerializer());
        all.put("typed2", type -> new Jackson2JsonRedisSerializer<>(type));
        all.put("snippet2", type -> snippet());
        all.put("jdk", type -> new JdkSerializationRedisSerializer());
        all.put("string", type -> new ByHand<>(type, injected::writeValueAsString, injected::readValue));
        return all;
    }

    /** The configuration found in countless blog posts, it writes the class name into an array around the value. */
    static RedisSerializer<?> snippet() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY);
        mapper.activateDefaultTyping(LaissezFaireSubTypeValidator.instance, ObjectMapper.DefaultTyping.NON_FINAL);
        Jackson2JsonRedisSerializer<Object> serializer = new Jackson2JsonRedisSerializer<>(Object.class);
        serializer.setObjectMapper(mapper);
        return serializer;
    }

}
