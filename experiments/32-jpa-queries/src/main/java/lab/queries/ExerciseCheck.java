package lab.queries;

import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 32-jpa-queries
/// ```
///
/// Starts modern on a random port with the database lesson_32 in the MySQL of bin/up, which is
/// dropped afterwards.
class ExerciseCheck {
  static final String SERVER = "jdbc:mysql://127.0.0.1:13306/",
      OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
  static int failed;
  static Connection db;
  static HttpClient http;
  static int port;

  record Sent(String sql, long rows) {}

  static int run(Path jar) throws Exception {
    db = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
    var drop = new Thread(ExerciseCheck::drop);
    Runtime.getRuntime().addShutdownHook(drop);
    tables();
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var log = Files.createTempFile("modern", ".log");
    var modern =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=" + port,
                "--spring.datasource.url=" + SERVER + "lesson_32" + OPTIONS)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    Runtime.getRuntime().addShutdownHook(new Thread(modern::destroyForcibly));
    try (var client = HttpClient.newHttpClient()) {
      http = client;
      for (int i = 0; ; i++) {
        try {
          get("/quotes/1");
          break;
        } catch (java.io.IOException e) {
          if (i == 300 || !modern.isAlive())
            throw new IllegalStateException("modern does not answer");
          Thread.sleep(100);
        }
      }
      get("/quotes");
      Thread.sleep(1500); // until the pool has opened its connections
      checks();
    } catch (Exception e) {
      failed++;
      System.out.println(
          "FAILED "
              + e
              + "\n"
              + String.join(
                  "\n",
                  Files.readAllLines(log).stream().filter(l -> !l.isBlank()).limit(40).toList()));
    } finally {
      modern.destroy();
      modern.waitFor();
      Files.delete(log);
      db.close();
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    return failed == 0 ? 0 : 1;
  }

  /**
   * 12 quotes. Lowest price of quote n is n*100, and it is not the first offer. Quote 12 has no
   * offers.
   */
  static void tables() throws SQLException {
    execute(
        "drop database if exists lesson_32",
        "create database lesson_32",
        """
        create table lesson_32.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_32.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """);
    for (int n = 1; n <= 12; n++) {
      execute(
          "insert into lesson_32.quote (id, origin, destination, depart_date, adults) values (%d, '%s', '%s', '2031-07-%02d', 1)"
              .formatted(n, n % 2 == 1 ? "HKG" : "SZX", n <= 6 ? "SIN" : "BKK", (n + 2) / 3));
      if (n == 12) continue;
      for (int extra : new int[] {50, 0, 70})
        execute(
            "insert into lesson_32.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price, currency, depart_at, valid_until) values (%d, 'alpha', 'CX%d', 'Cathay', 'ECONOMY', %d, 'CNY', '2031-07-01 08:00', '2031-06-01 00:00')"
                .formatted(n, n, n * 100 + extra));
    }
  }

  static void checks() throws Exception {
    var one = get("/quotes/1");
    check(
        "GET /quotes/1 still answers with its offers",
        "200 [150, 100, 170]",
        one.statusCode()
            + " "
            + list(
                json(one).path("offers"),
                o -> o.path("price").decimalValue().stripTrailingZeros().toPlainString()));

    var all = json(get("/quotes"));
    check(
        "no parameters: newest first", ids(IntStream.iterate(12, n -> n - 1).limit(12)), ids(all));
    check(
        "   page, size, total",
        "0 20 12",
        all.path("page") + " " + all.path("size") + " " + all.path("total"));
    check(
        "   quote 12 has no offers",
        "0 null",
        all.path("items").path(0).path("offers")
            + " "
            + all.path("items").path(0).path("lowest").asString("null"));
    var item = json(get("/quotes?to=SIN&sort=id&size=1")).path("items").path(0);
    check(
        "   one item",
        "1 HKG SIN 2031-07-01 1 3",
        String.join(
            " ",
            List.of("id", "from", "to", "departDate", "adults", "offers").stream()
                .map(f -> item.path(f).asString("?"))
                .toList()));
    check(
        "   its lowest price, which is not the first offer",
        "0",
        ""
            + (item.path("lowest").isNumber()
                ? item.path("lowest").decimalValue().compareTo(new BigDecimal(100))
                : "missing"));

    check("from", "[1, 3, 5, 7, 9, 11]", found("from=HKG"));
    check("from and to", "[7, 9, 11]", found("from=HKG&to=BKK"));
    check(
        "departFrom and departTo, both included",
        "[4, 5, 6, 7, 8, 9]",
        found("departFrom=2031-07-02&departTo=2031-07-03"));
    check(
        "lowest price from 300 to 500, both included",
        "[3, 4, 5]",
        found("minPrice=300&maxPrice=500"));
    check("only maxPrice", "[1, 2]", found("maxPrice=200"));
    check(
        "only minPrice: a quote without offers has no lowest price",
        "[10, 11]",
        found("minPrice=1000"));
    check(
        "everything together",
        "[5]",
        found(
            "from=HKG&to=SIN&departFrom=2031-07-02&departTo=2031-07-04&minPrice=100&maxPrice=900"));
    check(
        "nothing found: empty list, total 0",
        "[] 0",
        ids(json(get("/quotes?from=XXX"))) + " " + json(get("/quotes?from=XXX")).path("total"));

    var seen = new ArrayList<String>();
    for (int page = 0; page < 6; page++)
      seen.add(ids(json(get("/quotes?sort=-departDate&size=2&page=" + page))));
    check(
        "6 pages by -departDate, equal dates in the order of the ids",
        "[[10, 11], [12, 7], [8, 9], [4, 5], [6, 1], [2, 3]]",
        seen.toString());
    var late = json(get("/quotes?from=HKG&sort=id&size=2&page=1"));
    check(
        "page 1 of a filtered list",
        "[5, 7] 1 2 6",
        ids(late) + " " + late.path("page") + " " + late.path("size") + " " + late.path("total"));

    for (var bad :
        List.of(
            "sort=adults",
            "sort=nosuch",
            "sort=id;drop%20table%20quote",
            "sort=length(origin)",
            "sort=offers.price",
            "size=0",
            "size=101",
            "page=-1",
            "departFrom=yesterday",
            "minPrice=cheap")) {
      var answer = get("/quotes?" + bad);
      check(
          "400 for " + bad,
          "400 BAD_REQUEST",
          answer.statusCode()
              + " "
              + (answer.body().startsWith("{") ? json(answer).path("error").asString("?") : "?"));
    }

    int few = sql("size=2", 2).size(), many = sql("size=5", 5).size();
    check("the number of SELECTs does not depend on the size", "" + few, "" + many);
    sql("from=HKG&minPrice=100&maxPrice=1100&sort=departDate&size=3", 3);
  }

  /** At most: the page, the count, the figures of the offers. */
  static List<Sent> sql(String query, int size) throws Exception {
    Thread.sleep(20);
    long since =
        Long.parseLong(
            rows("select coalesce(max(timer_start), 0), 0 from"
                    + " performance_schema.events_statements_history")
                .getFirst()
                .sql);
    get("/quotes?" + query);
    Thread.sleep(50);
    var sent =
        rows(
            "select sql_text, rows_sent from performance_schema.events_statements_history e join"
                + " performance_schema.threads t using (thread_id) where t.processlist_db ="
                + " 'lesson_32' and e.timer_start > "
                + since
                + " and e.sql_text like 'select%quote%' order by e.timer_start");
    long read = sent.stream().mapToLong(Sent::rows).sum();
    check(
        query + ": 1 to 3 SELECTs, got " + sent.size(),
        "true",
        "" + (!sent.isEmpty() && sent.size() <= 3));
    check(
        "   MySQL makes the page: one has a limit",
        "true",
        "" + sent.stream().anyMatch(s -> s.sql.toLowerCase().matches("(?s).*\\blimit\\b.*")));
    check(
        "   at most " + (2 * size + 1) + " rows leave MySQL, got " + read,
        "true",
        "" + (read <= 2L * size + 1));
    if ("1".equals(System.getenv("LAB_SQL")))
      sent.forEach(s -> System.out.println("       " + s.rows + " rows: " + s.sql));
    return sent;
  }

  static String found(String query) throws Exception {
    return ids(json(get("/quotes?sort=id&" + query)));
  }

  static String ids(JsonNode page) {
    return list(page.path("items"), i -> i.path("id").asString("?"));
  }

  static String ids(IntStream ids) {
    return ids.boxed().toList().toString();
  }

  static String list(JsonNode array, java.util.function.Function<JsonNode, String> text) {
    return StreamSupport.stream(array.spliterator(), false).map(text).toList().toString();
  }

  static JsonNode json(HttpResponse<String> answer) {
    return JsonMapper.shared().readTree(answer.body());
  }

  static HttpResponse<String> get(String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  static List<Sent> rows(String sql) throws SQLException {
    try (var s = db.createStatement();
        var rs = s.executeQuery(sql)) {
      var list = new ArrayList<Sent>();
      while (rs.next()) list.add(new Sent(rs.getString(1), rs.getLong(2)));
      return list;
    }
  }

  static void execute(String... statements) throws SQLException {
    try (var s = db.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  static void drop() {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      s.execute("drop database if exists lesson_32");
    } catch (SQLException e) {
      System.err.println("lesson_32 not dropped: " + e);
    }
  }

  static void check(String what, String expected, String actual) {
    boolean ok = expected.equals(actual);
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok     " : "FAILED ")
            + what
            + (ok ? "" : "\n         expected " + expected + "\n         got      " + actual));
  }
}
