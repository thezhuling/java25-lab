package lab.ecosystem;

import java.util.List;

/** The two columns, and the verdict that follows from them by the rules written down beforehand. */
class Verdict {
  enum Declared {
    COVERS("covers 4.2"),
    LOWER("only lower versions"),
    NONE("nothing stated"),
    NOT_CONCERNED("no Spring dependency");

    final String text;

    Declared(String text) {
      this.text = text;
    }
  }

  record Component(String row, String versions, Declared declared, String source) {}

  /** Looked up on 2026-12-30. Look again before relying on it: this is the part that changes. */
  private static final List<Component> COMPONENTS =
      List.of(
          new Component(
              "spring-cloud-starter-alibaba-nacos-*",
              "2025.1.0.0, client 3.1.1, server 3.1.1",
              Declared.LOWER,
              "https://github.com/alibaba/spring-cloud-alibaba/blob/2025.1.x/README.md"),
          new Component(
              "xxl-job-core",
              "3.5.0, admin 3.5.0",
              Declared.NONE,
              "https://github.com/xuxueli/xxl-job/blob/3.5.0/pom.xml"),
          new Component(
              "redisson",
              "4.9.0, Redis 8.12.0",
              Declared.NOT_CONCERNED,
              "https://github.com/redisson/redisson/releases/tag/redisson-4.9.0"),
          new Component(
              "redisson-spring-boot-starter",
              "4.9.0, Redis 8.12.0",
              Declared.COVERS,
              "https://github.com/redisson/redisson/releases/tag/redisson-4.9.0"),
          new Component(
              "sentinel-core",
              "1.8.10",
              Declared.NOT_CONCERNED,
              "https://github.com/alibaba/Sentinel/releases/tag/1.8.10"),
          new Component(
              "sentinel-spring-webmvc-v6x-adapter",
              "1.8.10",
              Declared.NONE,
              "https://github.com/alibaba/Sentinel/releases/tag/1.8.10"),
          new Component(
              "spring-cloud-starter-alibaba-sentinel",
              "2025.1.0.0, Sentinel 1.8.9",
              Declared.LOWER,
              "https://github.com/alibaba/spring-cloud-alibaba/blob/2025.1.x/README.md"),
          new Component(
              "mapstruct",
              "1.7.0",
              Declared.NOT_CONCERNED,
              "https://github.com/mapstruct/mapstruct/releases/tag/1.7.0"),
          new Component(
              "springdoc-openapi-starter-webmvc-ui",
              "3.3.1",
              Declared.COVERS,
              "https://springdoc.org/"),
          new Component(
              "clickhouse-jdbc",
              "0.11.3, server 26.3.87.14",
              Declared.NOT_CONCERNED,
              "https://github.com/ClickHouse/clickhouse-java"));

  static String of(Declared declared, boolean allPassed) {
    // a failure is a question for people: is there a documented way round, is a fix on its way?
    if (!allPassed) return "WAIT or REPLACE, look for a fix upstream";
    return switch (declared) {
      case COVERS, NOT_CONCERNED -> "USE";
      case LOWER, NONE -> "WAIT";
    };
  }

  static void print(List<Section> sections) {
    System.out.println("\n== table, stated on 2026-12-30 and measured now");
    var format = "%-39s %-41s %-21s %-7s %s%n";
    System.out.printf(format, "component", "version", "stated by the project", "checks", "verdict");
    for (var c : COMPONENTS)
      for (var s : sections) {
        var count = s.results.get(c.row);
        if (count == null) continue;
        System.out.printf(
            format,
            c.row,
            c.versions,
            c.declared.text,
            count[0] + "/" + count[1],
            of(c.declared, count[0] == count[1]));
      }
    for (var s : sections)
      if (s.results.containsKey(s.name) && COMPONENTS.stream().noneMatch(c -> c.row.equals(s.name)))
        System.out.println(s.name + " did not run to its end, its row is incomplete");
  }
}
