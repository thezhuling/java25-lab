package lab.ecosystem;

import static lab.ecosystem.Report.*;

import org.redisson.api.RedissonClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The starter: the same server settings as Boot's own Redis support, no Redisson configuration. */
@SpringBootApplication
public class RedissonStarter {
  public static void main(String[] args) {
    var context =
        SpringApplication.run(
            RedissonStarter.class,
            "--spring.data.redis.host=127.0.0.1",
            "--spring.data.redis.port=" + System.getenv("REDIS_PORT"));
    try (context) {
      var redisson = context.getBean(RedissonClient.class);
      need(
          "P9",
          "RedissonClient from spring.data.redis.*, lock and unlock",
          () -> {
            var lock = redisson.getLock("lesson42:starter");
            var locked = lock.tryLock();
            lock.unlock();
            return locked;
          },
          x -> x.equals(true));
      need(
          "P9",
          "RedisTemplate runs on Redisson's connections",
          () -> context.getBean(RedisConnectionFactory.class).getClass().getSimpleName(),
          x -> x.equals("RedissonConnectionFactory"));
      need(
          "P9",
          "StringRedisTemplate writes, hash and expiry included",
          () -> {
            var template = context.getBean(StringRedisTemplate.class);
            template.opsForValue().set("lesson42:s", "v", java.time.Duration.ofMinutes(1));
            template.opsForHash().put("lesson42:h", "k", "v");
            return template.opsForValue().get("lesson42:s")
                + template.opsForHash().get("lesson42:h", "k")
                + (template.getExpire("lesson42:s") > 0);
          },
          x -> x.equals("vvtrue"));
      control(
          "P9",
          "a key that was never written",
          () -> context.getBean(StringRedisTemplate.class).opsForValue().get("lesson42:none"),
          x -> x == null);
    }
  }
}
