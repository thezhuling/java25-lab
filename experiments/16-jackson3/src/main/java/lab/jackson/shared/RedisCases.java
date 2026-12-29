package lab.jackson.shared;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/** Every value goes through a real RedisTemplate, only the value serializer changes. */
public class RedisCases {
  /** unmodifiable: Stream.toList() on the new side, List.of() on the old one. */
  public static Map<String, Object> payloads(List<String> unmodifiable) {
    Map<String, Object> all = new LinkedHashMap<>();
    all.put("quote", Models.Quote.sample());
    all.put("list", new ArrayList<>(List.of(Models.Quote.sample())));
    all.put("final", new Models.FinalMoney());
    all.put("long", 5L);
    all.put("decimal", new BigDecimal("1200.50"));
    Models.EnumHolder status = new Models.EnumHolder();
    status.status = Models.WithToString.OPEN;
    all.put("enum", status);
    Models.TimeHolder time = new Models.TimeHolder();
    time.at = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
    all.put("time", time);
    Models.Phone phone = new Models.Phone();
    phone.setIPhone("x");
    all.put("iPhone", phone);
    Models.ListHolder tags = new Models.ListHolder();
    tags.tags = unmodifiable;
    all.put("toList", tags);
    return all;
  }

  @SuppressWarnings("unchecked")
  static RedisTemplate<String, Object> template(
      LettuceConnectionFactory redis, RedisSerializer<?> values) {
    RedisTemplate<String, Object> template = new RedisTemplate<>();
    template.setConnectionFactory(redis);
    template.setKeySerializer(new StringRedisSerializer());
    template.setValueSerializer((RedisSerializer<Object>) values);
    template.afterPropertiesSet();
    return template;
  }

  /** A serializer may be bound to one class, so it is created per payload. */
  public static void write(
      String side,
      int port,
      Map<String, Object> payloads,
      Map<String, Function<Class<?>, RedisSerializer<?>>> serializers) {
    with(
        port,
        redis ->
            serializers.forEach((name, factory) ->
                payloads.forEach((id, value) -> {
                  String key = side + ":" + name + ":" + id;
                  try {
                    template(redis, factory.apply(value.getClass())).opsForValue().set(key, value);
                    Text.emit(
                        "written",
                        side,
                        name,
                        id,
                        new String(raw(redis, key), StandardCharsets.UTF_8));
                  } catch (Exception e) {
                    Text.emit("written", side, name, id, "! " + Text.error(e));
                  }
                })));
  }

  private static byte[] raw(LettuceConnectionFactory redis, String key) {
    return (byte[]) (Object) template(redis, RedisSerializer.byteArray()).opsForValue().get(key);
  }

  /** pairs: "writer side:writer serializer" to the names of the serializers that read it. */
  public static void read(
      String side,
      int port,
      Map<String, Object> payloads,
      Map<String, Function<Class<?>, RedisSerializer<?>>> serializers,
      Map<String, List<String>> pairs) {
    with(
        port,
        redis ->
            pairs.forEach((writer, readers) ->
                readers.forEach(name ->
                    payloads.forEach((id, expected) -> {
                      String result;
                      try {
                        Object actual =
                            template(redis, serializers.get(name).apply(expected.getClass()))
                                .opsForValue()
                                .get(writer + ":" + id);
                        String diff =
                            actual == null
                                ? "none not written"
                                : Text.diff("value", expected, actual);
                        result = diff == null ? "ok" : diff;
                      } catch (Exception e) {
                        result = "FAIL " + Text.error(e);
                      }
                      Text.emit("read", side, writer, name, id, result);
                    }))));
  }

  private interface Work {
    void run(LettuceConnectionFactory redis);
  }

  private static void with(int port, Work work) {
    LettuceConnectionFactory redis = new LettuceConnectionFactory("127.0.0.1", port);
    redis.afterPropertiesSet();
    // needed since Spring Data 3.2, unknown to 2.7
    try {
      redis.getClass().getMethod("start").invoke(redis);
    } catch (NoSuchMethodException e) {
      /* 2.7 */
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
    try {
      work.run(redis);
    } finally {
      redis.destroy();
    }
  }
}
