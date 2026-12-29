package lab.data;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 31-data-jpa-4
/// ```
///
/// Starts modern on a random port with the database lesson_31, which is dropped afterwards.
class ExerciseCheck {
  static int failed;

  static int run(Path jar, Database db) throws Exception {
    db.run(
        """
        create table lesson_31.quote (id bigint not null auto_increment primary key, origin char(3) not null, destination char(3) not null, depart_date date not null,
          adults int not null, created_at datetime(3) not null default current_timestamp(3))\
        """,
        """
        create table lesson_31.quote_offer (id bigint not null auto_increment primary key, quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not null,
          carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2) not null, currency char(3) not null, baggage varchar(32) null,
          depart_at datetime not null, valid_until datetime not null, key idx_quote (quote_id))\
        """,
        "insert into lesson_31.quote (id, origin, destination, depart_date, adults) values (1,"
            + " 'HKG', 'SIN', '2031-07-01', 2), (2, 'SZX', 'BKK', '2031-07-02', 1)",
        // the prices are not in the order of the ids
        "insert into lesson_31.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, baggage, depart_at, valid_until) values"
            + " (1,'alpha','CX1','Cathay','ECONOMY',900,'CNY','20kg','2031-07-01 08:00','2031-06-01"
            + " 00:00'), (1,'beta','CX2','Cathay','ECONOMY',700,'CNY',null,'2031-07-01"
            + " 09:00','2031-06-01"
            + " 00:00'),(1,'gamma','CX3','Cathay','ECONOMY',800,'CNY','30kg','2031-07-01"
            + " 10:00','2031-06-01 00:00')");
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var log = Files.createTempFile("modern", ".log");
    var process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.timezone=Asia/Shanghai",
                "-jar",
                jar.toString(),
                "--server.port=" + port,
                "--spring.datasource.url=" + Database.URL)
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    Proc.all.add(process);
    try (var http = HttpClient.newHttpClient()) {
      for (int i = 0; ; i++) {
        try {
          get(http, port, 1);
          break;
        } catch (java.io.IOException e) {
          if (i == 300 || !process.isAlive())
            throw new IllegalStateException("modern does not answer");
          Thread.sleep(100);
        }
      }
      for (long id : List.of(1L, 2L, 999L)) get(http, port, id);
      Thread.sleep(1500); // until the pool has opened its connections
      var one = counted(db, http, port, 1, "a quote with 3 offers");
      check("status", "200", "" + one.statusCode());
      var quote = json(one);
      check(
          "the quote itself",
          "1 HKG SIN 2031-07-01 2",
          String.join(
              " ",
              text(quote, "id"),
              text(quote, "from"),
              text(quote, "to"),
              text(quote, "departDate"),
              text(quote, "adults")));
      var offers = new ArrayList<String>();
      quote
          .path("offers")
          .forEach(o ->
              offers.add(
                  text(o, "flightNo")
                      + " "
                      + o.path("price").decimalValue().stripTrailingZeros().toPlainString()
                      + " "
                      + text(o, "baggage")));
      check(
          "its offers, by id and not by price",
          "[CX1 900 20kg, CX2 700 null, CX3 800 30kg]",
          offers.toString());
      check("cheapest is still the first offer", "CX1", text(quote.path("cheapest"), "flightNo"));
      var empty = counted(db, http, port, 2, "a quote without offers");
      check(
          "status, offers and cheapest",
          "200 [] null",
          empty.statusCode()
              + " "
              + json(empty).path("offers")
              + " "
              + text(json(empty), "cheapest"));
      check(
          "status of an unknown id",
          "404",
          "" + counted(db, http, port, 999, "an id that does not exist").statusCode());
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
      process.destroy();
      process.waitFor();
      Files.delete(log);
    }
    System.out.println(
        failed == 0 ? "EXERCISE PASSED" : "EXERCISE NOT YET DONE: " + failed + " failed");
    return failed == 0 ? 0 : 1;
  }

  static HttpResponse<String> counted(Database db, HttpClient http, int port, long id, String what)
      throws Exception {
    db.reset();
    var answer = get(http, port, id);
    var c = db.commands();
    check("GET " + what + " sends 1 command", "1 (1 select)", c.all() + " (" + c.kinds() + ")");
    return answer;
  }

  static HttpResponse<String> get(HttpClient http, int port, long id) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes/" + id))
            .timeout(Duration.ofSeconds(10))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  static JsonNode json(HttpResponse<String> answer) {
    return JsonMapper.shared().readTree(answer.body());
  }

  static String text(JsonNode node, String field) {
    return node.path(field).asString("null");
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
