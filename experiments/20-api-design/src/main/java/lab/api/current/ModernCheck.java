package lab.api.current;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lab.api.shared.Raw;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 20-api-design
/// ```
///
/// Starts modern on a random port with its own database lesson_20 in the MySQL of bin/up, which is
/// dropped afterwards. The old answers are compared with samples/golden/modern.
class ModernCheck {
  static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static final String V1 = "X-API-Version: 1.0", V2 = "X-API-Version: 2.0";

  /** Numbers keep their exact text: 894.30 is not 894.3. */
  static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  static int failed, checks;
  static int port;

  public static void main(String[] args) throws Exception {
    var golden =
        Path.of(System.getProperty("java.class.path").split(":")[0])
            .resolve("../../../../samples/golden/modern")
            .normalize();
    var log = Files.createTempFile("modern", ".log");
    Process modern = null;
    boolean finished = false;
    try {
      database(JSON.readTree(body(golden, "02-find-ok")));
      var command =
          new ArrayList<>(
              List.of(
                  Path.of(System.getProperty("java.home"), "bin/java").toString(),
                  "-Duser.timezone=Asia/Shanghai",
                  "-jar",
                  args[0],
                  "--server.port=0",
                  "--spring.datasource.url=" + MYSQL + "lesson_20" + OPTIONS));
      modern =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      Runtime.getRuntime().addShutdownHook(new Thread(modern::destroy));
      port = port(modern, log);
      old(golden);
      current(JSON.readTree(body(golden, "02-find-ok")));
      finished = true;
    } catch (Exception e) {
      System.out.println("FAILED  " + e);
    } finally {
      if (modern != null) modern.destroyForcibly().waitFor();
      Files.delete(log);
      try {
        sql("drop database if exists lesson_20");
      } catch (java.sql.SQLException e) {
        System.out.println("lesson_20 not dropped: " + e.getMessage());
      }
    }
    boolean passed = finished && failed == 0;
    System.out.println(
        passed
            ? "EXERCISE PASSED"
            : "EXERCISE FAILED, " + failed + " of " + checks + (finished ? "" : ", stopped early"));
    System.exit(passed ? 0 : 1);
  }

  static void old(Path golden) throws Exception {
    String
        bad = "body: {\"from\":\"HKG\",\"to\":\"TPE\",\"departDate\":\"2027-02-30\",\"adults\":1}",
        json = "Content-Type: application/json";
    same("no version: GET /quotes/1", golden, "02-find-ok", Raw.send(port, "GET", "/quotes/1"));
    check(
        Raw.send(port, "GET", "/quotes/1").body.equals(Raw.send(port, "GET", "/quotes/1", V1).body),
        "version 1.0: GET /quotes/1, the same bytes as without a version",
        "");
    same(
        "no version: GET /quotes/999999",
        golden,
        "12-not-found",
        Raw.send(port, "GET", "/quotes/999999"));
    same(
        "no version: GET /quotes/1/",
        golden,
        "13-trailing-slash",
        Raw.send(port, "GET", "/quotes/1/"));
    var post = Raw.send(port, "POST", "/quotes", json, bad);
    same("no version: POST /quotes with a bad date", golden, "11-bad-date", post);
    check(
        Raw.send(port, "GET", "/actuator/health").status == 200,
        "/actuator/health still answers 200",
        "");
    var deprecation = Raw.send(port, "GET", "/quotes/1").headers.get("Deprecation");
    check(
        deprecation != null && deprecation.matches("@\\d+"),
        "GET /quotes/1 without a version carries Deprecation: @<seconds>",
        deprecation);
    check(
        !post.headers.containsKey("Deprecation"),
        "POST /quotes is not deprecated and does not say so",
        post.headers.get("Deprecation"));
  }

  static void current(JsonNode v1) throws Exception {
    var r = Raw.send(port, "GET", "/quotes/1", V2);
    var v2 = tree(r);
    check(
        r.status == 200
            && Set.copyOf(v2.propertyNames())
                .equals(Set.of("id", "route", "departDate", "adults", "offers")),
        "version 2.0: id, route, departDate, adults, offers and nothing else",
        r.status + " " + v2.propertyNames());
    check(
        v2.path("route").equals(JSON.readTree("{\"from\":\"HKG\",\"to\":\"TPE\"}")),
        "   route is {\"from\", \"to\"}",
        v2.path("route"));
    check(
        flat(v2.path("offers"), "$", new TreeMap<>())
                .equals(flat(v1.path("offers"), "$", new TreeMap<>()))
            && v2.path("id").equals(v1.path("id"))
            && v2.path("departDate").equals(v1.path("departDate")),
        "   offers, id and departDate are those of 1.0",
        "");
    check(
        !r.headers.containsKey("Deprecation"),
        "   2.0 is not deprecated",
        r.headers.get("Deprecation"));
    var missing = Raw.send(port, "GET", "/quotes/999999", V2);
    var problem = tree(missing);
    check(
        missing.status == 404 && missing.type().startsWith("application/problem+json"),
        "version 2.0, unknown id: 404 as application/problem+json",
        missing.status + " " + missing.type());
    check(
        problem.path("status").asInt(0) == 404
            && problem.path("code").asString("").equals("QUOTE_NOT_FOUND"),
        "   with status 404 and code QUOTE_NOT_FOUND",
        missing.body);
    check(
        Raw.send(port, "GET", "/quotes/1", "X-API-Version: 3.0").status == 400,
        "version 3.0: 400",
        "");
  }

  /** Like bin/samples: every value has to be the same text, the order of the fields may differ. */
  static void same(String what, Path golden, String name, Raw r) throws Exception {
    var file = Files.readString(golden.resolve(name + ".txt")).split("\n", 2);
    Map<String, String> wanted = flat(JSON.readTree(file[1]), "$", new TreeMap<>()),
        seen = flat(tree(r), "$", new TreeMap<>());
    check(
        Integer.parseInt(file[0]) == r.status && wanted.equals(seen),
        what + " as in " + name,
        r.status + " " + r.body);
  }

  /** {"$.offers[0].price": "894.30"} */
  static Map<String, String> flat(JsonNode node, String path, Map<String, String> out) {
    if (node.isContainer() && !node.isEmpty()) {
      if (node.isObject())
        node.properties().stream()
            .filter(p -> !p.getKey().equals("timestamp"))
            .forEach(p -> flat(p.getValue(), path + "." + p.getKey(), out));
      else for (int i = 0; i < node.size(); i++) flat(node.get(i), path + "[" + i + "]", out);
    } else out.put(path, node.toString());
    return out;
  }

  static void check(boolean ok, String what, Object seen) {
    checks++;
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok      " : "FAILED  ")
            + what
            + (ok || String.valueOf(seen).isEmpty() ? "" : "\n        saw " + seen));
  }

  static JsonNode tree(Raw r) {
    try {
      return JSON.readTree(r.body);
    } catch (RuntimeException e) {
      return JSON.createObjectNode();
    }
  }

  static String body(Path golden, String name) throws Exception {
    return Files.readString(golden.resolve(name + ".txt")).split("\n", 2)[1];
  }

  /** The tables of docker/init/schema.sql with the quote that the golden sample shows. */
  static void database(JsonNode quote) throws Exception {
    sql(
        "drop database if exists lesson_20",
        "create database lesson_20",
        "create table lesson_20.quote (id bigint not null auto_increment primary key, origin"
            + " char(3) not null, destination char(3) not null, depart_date date not null, adults"
            + " int not null, created_at datetime(3) not null default current_timestamp(3))"
            + " character set utf8mb4",
        "create table lesson_20.quote_offer (id bigint not null auto_increment primary key,"
            + " quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not"
            + " null, carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2)"
            + " not null, currency char(3) not null, baggage varchar(32) null, depart_at datetime"
            + " not null, valid_until datetime not null, key idx_quote (quote_id)) character set"
            + " utf8mb4",
        "insert into lesson_20.quote (id, origin, destination, depart_date, adults) values (1,"
            + " 'HKG', 'TPE', '2027-03-01', 2)");
    try (var c = DriverManager.getConnection(MYSQL + "lesson_20" + OPTIONS, "root", "lab");
        var insert =
            c.prepareStatement(
                "insert into quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
                    + " currency, baggage, depart_at, valid_until) values (1,?,?,?,?,?,?,?,?,?)")) {
      for (var o : quote.get("offers")) {
        int i = 1;
        for (var field : List.of("supplier", "flightNo", "carrier", "cabin", "price", "currency"))
          insert.setString(i++, o.get(field).asString());
        insert.setString(i++, o.get("baggage").isNull() ? null : o.get("baggage").asString());
        insert.setString(i++, o.get("departAt").asString().replace('T', ' '));
        insert.setString(i, "2027-03-01 00:00:00"); // 2027-02-28T16:00Z in the time zone of modern
        insert.executeUpdate();
      }
    }
  }

  static void sql(String... statements) throws java.sql.SQLException {
    try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  static int port(Process modern, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      var m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return Integer.parseInt(m.group(1));
      if (!modern.isAlive()) break;
      Thread.sleep(200);
    }
    var lines = Files.readAllLines(log);
    throw new IllegalStateException(
        "modern did not start\n"
            + String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size())));
  }
}
