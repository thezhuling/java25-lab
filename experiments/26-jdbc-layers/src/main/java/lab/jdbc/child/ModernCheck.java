package lab.jdbc.child;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Not an experiment, this checks the exercise:
///
/// ```
/// LAB_CHECK=modern/target/modern.jar bin/lesson 26-jdbc-layers
/// ```
///
/// Starts modern on a random port with a pool of one connection and its own database lesson_26,
/// which is dropped afterwards.
public class ModernCheck {
  static final Pattern LINE =
      Pattern.compile(
          "jdbc layers: pool=(\\S+) handle=(\\S+) physical=(\\S+) driver=(\\S+) jdbc=(\\S+)"
              + " statement=([\\w.$]+)");
  static int failed;

  public static void main(String[] args) throws Exception {
    String driver = inJar(args[0]);
    var log = Files.createTempFile("modern", ".log");
    Process modern = null;
    boolean finished = false;
    try {
      tables();
      modern =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin/java").toString(),
                  "-Duser.timezone=Asia/Shanghai",
                  "-jar",
                  args[0],
                  "--server.port=0",
                  "--spring.datasource.url=" + Db.MYSQL + "lesson_26" + Db.OPTIONS,
                  "--spring.datasource.hikari.maximum-pool-size=1",
                  "--spring.datasource.hikari.connection-timeout=3000")
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      Runtime.getRuntime().addShutdownHook(new Thread(modern::destroy));
      int port = port(modern, log);
      for (int i = 0; i < 25 && !LINE.matcher(Files.readString(log)).find(); i++) Thread.sleep(200);
      var lines = LINE.matcher(Files.readString(log)).results().toList();
      check(lines.size() == 1, "exactly one line \"jdbc layers: ...\" at start", lines.size());
      if (!lines.isEmpty()) {
        var l = lines.getFirst();
        System.out.println("        " + l.group());
        check(
            l.group(1).equals("com.zaxxer.hikari.HikariDataSource"),
            "pool is the class of the DataSource",
            l.group(1));
        check(
            l.group(2).equals("com.zaxxer.hikari.pool.HikariProxyConnection"),
            "handle is what the pool hands out",
            l.group(2));
        check(
            l.group(3).equals("com.mysql.cj.jdbc.ConnectionImpl"),
            "physical is the connection of the driver",
            l.group(3));
        check(
            l.group(4).equals(driver),
            "driver is the version inside the jar, " + driver,
            l.group(4));
        check(l.group(5).equals("4.2"), "jdbc is the version the driver reports", l.group(5));
        check(
            l.group(6).equals("com.mysql.cj.jdbc.ClientPreparedStatement"),
            "statement is the prepared statement of the driver",
            l.group(6));
      }
      for (int i = 1; i <= 2; i++) {
        var answer =
            HttpClient.newHttpClient()
                .send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/quotes/1"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString());
        check(
            answer.statusCode() == 200 && answer.body().contains("\"CX564\""),
            "GET /quotes/1 answers, request " + i + ": the only connection went back to the pool",
            answer.statusCode() + " " + answer.body());
      }
      finished = true;
    } catch (Exception e) {
      System.out.println("FAILED  " + e);
    } finally {
      if (modern != null) modern.destroyForcibly().waitFor();
      Files.delete(log);
      Db.drop();
    }
    boolean passed = finished && failed == 0;
    System.out.println(
        passed
            ? "EXERCISE PASSED"
            : "EXERCISE FAILED, " + failed + " checks" + (finished ? "" : ", stopped early"));
    System.exit(passed ? 0 : 1);
  }

  /**
   * The version of the driver in the jar. Also checks that no class of modern names a class of the
   * driver or the pool.
   */
  static String inJar(String jar) throws Exception {
    String version = "none";
    boolean clean = true;
    try (var file = new JarFile(jar)) {
      for (var e : file.stream().toList()) {
        var m = Pattern.compile("BOOT-INF/lib/mysql-connector-j-(.+)\\.jar").matcher(e.getName());
        if (m.matches()) version = m.group(1);
        if (!e.getName().matches("BOOT-INF/classes/.*\\.class")) continue;
        try (var in = file.getInputStream(e)) {
          if (Pattern.compile("com[/.](mysql|zaxxer)[/.]")
              .matcher(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1))
              .find()) {
            clean = false;
            System.out.println(
                "        " + e.getName() + " names a class of the driver or the pool");
          }
        }
      }
    }
    check(
        clean,
        "the classes of modern know only java.sql and javax.sql, not the driver or the pool",
        "");
    return version;
  }

  static void tables() throws Exception {
    Db.sql(
        "drop database if exists lesson_26",
        "create database lesson_26 character set utf8mb4",
        "create table lesson_26.quote (id bigint not null auto_increment primary key, origin"
            + " char(3) not null, destination char(3) not null, depart_date date not null, adults"
            + " int not null, created_at datetime(3) not null default current_timestamp(3))",
        "create table lesson_26.quote_offer (id bigint not null auto_increment primary key,"
            + " quote_id bigint not null, supplier varchar(16) not null, flight_no varchar(8) not"
            + " null, carrier varchar(64) not null, cabin varchar(16) not null, price decimal(12,2)"
            + " not null, currency char(3) not null, baggage varchar(32) null, depart_at datetime"
            + " not null, valid_until datetime not null, key idx_quote (quote_id))",
        "insert into lesson_26.quote (id, origin, destination, depart_date, adults) values (1,"
            + " 'HKG', 'TPE', '2027-03-01', 2)",
        "insert into lesson_26.quote_offer (quote_id, supplier, flight_no, carrier, cabin, price,"
            + " currency, depart_at, valid_until) values (1, 'alpha', 'CX564', 'Cathay', 'Y',"
            + " 894.30, 'HKD', '2027-03-01 08:00:00', '2027-03-01 00:00:00')");
  }

  static int port(Process modern, Path log) throws Exception {
    for (int i = 0; i < 300; i++) {
      Matcher m = Pattern.compile("Tomcat started on port (\\d+)").matcher(Files.readString(log));
      if (m.find()) return Integer.parseInt(m.group(1));
      if (!modern.isAlive()) break;
      Thread.sleep(200);
    }
    List<String> lines = Files.readAllLines(log);
    throw new IllegalStateException(
        "modern did not start\n"
            + String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size())));
  }

  static void check(boolean ok, String what, Object seen) {
    if (!ok) failed++;
    System.out.println(
        (ok ? "ok      " : "FAILED  ")
            + what
            + (ok || String.valueOf(seen).isEmpty() ? "" : ", saw " + seen));
  }
}
