package lab.ecosystem;

import java.util.List;
import java.util.Map;

/** The components that print their own checks. */
class Components {
  static void redisson(Section s) throws Exception {
    var port = Docker.freePort();
    Docker.run("redis", "128m", Map.of(port, 6379), Map.of(), "redis:8.12.0");
    Docker.waitUntil("redis", 30, "redis-cli", "ping");
    var env = Map.of("REDIS_PORT", "" + port);
    s.oneShot("redisson", new Child.Setup("redisson", "RedissonCore", env));
    s.oneShot(
        "redisson-spring-boot-starter",
        new Child.Setup("redisson-starter", "RedissonStarter", env));
    // what JEP 498 plans as the default of a later JDK
    var strict =
        new Child(
            new Child.Setup("redisson", "RedissonCore", env)
                .jvm("--sun-misc-unsafe-memory-access=deny"));
    var exit = strict.finish(60);
    s.info("JDK", "with sun.misc.Unsafe memory access denied", outcome(strict, exit));
    Docker.remove("redis");
  }

  static void sentinel(Section s) throws Exception {
    var setup = new Child.Setup("sentinel", "SentinelCore", Map.of());
    s.oneShot("sentinel-core", setup, "core");
    s.oneShot("sentinel-spring-webmvc-v6x-adapter", setup, "mvc");
    s.oneShot(
        "spring-cloud-starter-alibaba-sentinel",
        new Child.Setup(
            "sentinel-starter",
            "SentinelStarter",
            Map.of("SENTINEL_PORT", "" + Docker.freePort())));
  }

  static void mapstruct(Section s) throws Exception {
    s.oneShot("mapstruct", new Child.Setup("mapstruct", "MapStruct", Map.of()));
  }

  static void springdoc(Section s) throws Exception {
    for (var mode : List.of("default", "snake", "snake-resolver", "nullable"))
      s.oneShot(
          "springdoc-openapi-starter-webmvc-ui",
          new Child.Setup("springdoc", "Springdoc", Map.of()),
          mode);
  }

  static void clickhouse(Section s) throws Exception {
    var port = Docker.freePort();
    var password = Main.secret();
    Docker.run(
        "clickhouse",
        "900m",
        Map.of(port, 8123),
        Map.of("CLICKHOUSE_USER", "lab", "CLICKHOUSE_PASSWORD", password),
        "clickhouse/clickhouse-server:26.3.87.14-alpine");
    Docker.waitUntil("clickhouse", 60, "wget", "-qO-", "http://127.0.0.1:8123/ping");
    var env = Map.of("CLICKHOUSE_PORT", "" + port, "CLICKHOUSE_PASSWORD", password);
    s.oneShot("clickhouse-jdbc", new Child.Setup("clickhouse", "ClickHouse", env));
    s.oneShot(
        "clickhouse-jdbc",
        new Child.Setup("clickhouse", "ClickHouse", env),
        "jdbc_ignore_unsupported_values=true");
    Docker.remove("clickhouse");
  }

  static String outcome(Child child, int exit) {
    synchronized (child.log) {
      var checks = child.log.stream().filter(l -> l.startsWith("@")).toList();
      var failed = checks.stream().filter(l -> l.contains("|FAILED|")).count();
      var why =
          child.log.stream()
              .filter(l -> l.contains("UnsupportedOperationException"))
              .findFirst()
              .orElse("");
      return "exit code %d, %d checks, %d failed %s"
          .formatted(exit, checks.size(), failed, Main.clean(why.strip()));
    }
  }
}
