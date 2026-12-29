package lab.jackson.shared;

import java.nio.charset.StandardCharsets;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/** StringRedisSerializer plus a mapper called by hand, the way most services write their caches. */
public class ByHand<T> implements RedisSerializer<T> {
  public interface Write {
    String apply(Object value) throws Exception;
  }

  public interface Read {
    <V> V apply(String json, Class<V> type) throws Exception;
  }

  private final StringRedisSerializer strings = new StringRedisSerializer(StandardCharsets.UTF_8);
  private final Class<T> type;
  private final Write write;
  private final Read read;

  public ByHand(Class<T> type, Write write, Read read) {
    this.type = type;
    this.write = write;
    this.read = read;
  }

  @Override
  public byte[] serialize(T value) {
    try {
      return strings.serialize(write.apply(value));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public T deserialize(byte[] bytes) {
    try {
      return bytes == null ? null : read.apply(strings.deserialize(bytes), type);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
