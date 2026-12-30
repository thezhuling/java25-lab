package lab.ecosystem;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Four jobs, a wrong token, and an executor that comes back on another port. */
class XxlJob {
  private static final String DATABASE = "lesson_42";
  private static final String SERVER = "jdbc:mysql://127.0.0.1:13306/";
  private static final String OPTIONS =
      "?useSSL=false&allowPublicKeyRetrieval=true&allowMultiQueries=true";
  private static final String TABLES =
      "https://raw.githubusercontent.com/xuxueli/xxl-job/3.5.0/doc/db/tables_xxl_job.sql";
  private static final String ROW = "xxl-job-core";
  private static volatile boolean created;

  static void run(Section s) throws Exception {
    try {
      createDatabase();
      jobs(s);
    } finally {
      Files.writeString(Main.logFile("xxl-job-admin"), Docker.logs("xxl-job", 2000));
      Docker.remove("xxl-job");
      dropDatabase();
    }
  }

  private static void jobs(Section s) throws Exception {
    var token = Main.secret();
    // since 3.5.0 each executor group has its own token. The admin reads the groups once every 30
    // s,
    // so this one is there before it starts
    update(
        "insert into xxl_job_group (id, app_name, name, address_type, access_token, update_time)"
            + " values (42, 'lesson42', 'lesson42', 0, '"
            + token
            + "', now())");
    var port = Docker.freePort();
    var admin = "http://127.0.0.1:" + port;
    Docker.run(
        "xxl-job",
        "900m",
        Map.of(port, 8080),
        Map.of(
            "JAVA_OPTS",
            "-Xmx300m",
            "PARAMS",
            // the MySQL of this repository listens on the loopback address of the host
            "--spring.datasource.url=jdbc:mysql://host.docker.internal:13306/"
                + DATABASE
                + "?useUnicode=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&useSSL=false"
                + " --spring.datasource.username=root --spring.datasource.password=lab"),
        "--platform",
        "linux/amd64",
        "--add-host",
        "host.docker.internal:host-gateway",
        "xuxueli/xxl-job-admin:3.5.0");
    var up = Main.await(150, () -> status(admin + "/auth/login") == 200);
    if (up < 0) throw new IllegalStateException("no admin after 150 s\n" + Docker.logs("xxl-job"));
    s.info("", "admin up after (emulated, there is only an amd64 image)", "%.0f s".formatted(up));

    var first = Docker.freePort();
    try (var wrong = new Child(executor(admin, first, Main.secret())).ready()) {
      Thread.sleep(5000);
      s.control(
          ROW, "", "wrong access token: not registered", registry().isEmpty(), registry() + "");
    }
    var executor = new Child(executor(admin, first, token)).ready();
    try {
      s.need(
          ROW,
          "P8",
          "registers",
          Main.await(40, () -> !registry().isEmpty()) >= 0,
          "" + registry());
      var known = Main.await(60, () -> addresses().contains(":" + first));
      s.info("P8", "address list of the group filled", "%.0f s after that".formatted(known));

      job(1, "good", 0);
      job(2, "boom", 0);
      job(3, "polite", 2);
      job(4, "stubborn", 2);
      trigger(1, 2, 3, 4);
      var good = result(1);
      s.need(ROW, "P8", "job succeeds", good.startsWith("200"), good);
      var boom = result(2);
      s.need(
          ROW,
          "P8",
          "job throws: recorded as failed",
          boom.startsWith("500") && boom.contains("supplier list is empty"),
          boom);
      var polite = result(3);
      s.need(ROW, "P8", "job runs 8 s, timeout 2 s: failed", polite.startsWith("502"), polite);
      s.info("P8", "job that ignores the interrupt, timeout 2 s", result(4));
      Thread.sleep(5000);
      s.info("P8", "what the two jobs saw", executor.ask("events"));
    } finally {
      executor.close();
    }
    s.info("P8", "executor stopped in order, registry", "" + registry());

    var second = Docker.freePort();
    var start = System.nanoTime();
    try (var again = new Child(executor(admin, second, token)).ready()) {
      s.need(
          ROW,
          "P8",
          "restarted on another port, registers",
          Main.await(20, () -> registry().toString().contains(":" + second)) >= 0,
          "" + registry());
      Main.await(90, () -> addresses().contains(":" + second));
      job(5, "good", 0);
      trigger(5);
      var result = result(5);
      s.need(
          ROW,
          "P8",
          "a job runs in the new process",
          result.startsWith("200") && result.contains("" + second),
          result + " (%.0f s after the restart)".formatted(Main.since(start)));
      s.warnings(again);
    }
  }

  private static Child.Setup executor(String admin, int port, String token) {
    return new Child.Setup(
        "xxl-job",
        "XxlApp",
        Map.of("ADMIN", admin, "EXECUTOR_PORT", "" + port, "ACCESS_TOKEN", token));
  }

  private static int status(String url) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client
          .send(HttpRequest.newBuilder(URI.create(url)).build(), BodyHandlers.discarding())
          .statusCode();
    }
  }

  // ---- the database of the admin, instead of clicks in its console

  private static void job(int id, String handler, int timeout) throws SQLException {
    update(
        """
        insert into xxl_job_info (id, job_group, name, schedule_type, schedule_conf,
          misfire_strategy, executor_route_strategy, executor_handler, executor_param,
          executor_block_strategy, executor_timeout, glue_type, glue_updatetime,
          add_time, update_time)
        values (%d, 42, '%s', 'FIX_RATE', '86400', 'DO_NOTHING', 'FIRST', '%s', '',
          'SERIAL_EXECUTION', %d, 'BEAN', now(), now(), now())
        """
            .formatted(4200 + id, handler, handler, timeout));
  }

  /** One run now, the next one tomorrow. */
  private static void trigger(int... ids) throws SQLException {
    for (var id : ids)
      update(
          "update xxl_job_info set trigger_status = 1, trigger_next_time = "
              + (System.currentTimeMillis() + 6000)
              + " where id = "
              + (4200 + id));
  }

  private static String result(int id) throws Exception {
    var sql =
        "select concat(handle_code, ' ', coalesce(handle_msg, ''), ' trigger ', trigger_code)"
            + " from xxl_job_log where job_id = "
            + (4200 + id)
            + " and (handle_code <> 0 or trigger_code not in (0, 200))";
    if (Main.await(40, () -> !query(sql).isEmpty()) < 0)
      return "no result after 40 s, trigger_msg "
          + query("select trigger_msg from xxl_job_log where job_id = " + (4200 + id));
    // the message is the whole stack trace, the interesting line is the last cause
    return query(sql)
        .getFirst()
        .replaceAll("\\s+", " ")
        .replaceAll(
            "^(\\d+ .{60}).* Caused by: (.{1,80}?) at .*( trigger \\d+)$", "$1... Caused by: $2$3");
  }

  private static List<String> registry() throws SQLException {
    return query("select registry_value from xxl_job_registry where registry_key = 'lesson42'");
  }

  private static String addresses() throws SQLException {
    return String.valueOf(query("select address_list from xxl_job_group where id = 42"));
  }

  /** The script is under the GPL, so it is downloaded and never kept in this MIT repository. */
  private static void createDatabase() throws Exception {
    String script;
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(HttpRequest.newBuilder(URI.create(TABLES)).build(), BodyHandlers.ofString());
      if (response.statusCode() != 200)
        throw new IllegalStateException(TABLES + " answered " + response.statusCode());
      script = response.body();
    }
    // it names the database itself, and another check of this repository uses that name
    script = script.replace("`xxl_job`", "`" + DATABASE + "`");
    if (script.replace("xxl_job_", "").contains("xxl_job"))
      throw new IllegalStateException("the script still names the database xxl_job");
    var file = Files.writeString(Main.temp("sql").resolve("tables.sql"), script);
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var statement = c.createStatement()) {
      created = true;
      statement.execute("drop database if exists " + DATABASE);
      statement.execute(Files.readString(file));
      // the sample jobs of the script are of no use here
      statement.execute("delete from " + DATABASE + ".xxl_job_info");
    }
  }

  static void dropDatabase() {
    if (!created) return;
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var statement = c.createStatement()) {
      statement.execute("drop database if exists " + DATABASE);
      created = false;
    } catch (SQLException e) {
      System.err.println("could not drop " + DATABASE + ": " + e.getMessage());
    }
  }

  private static void update(String sql) throws SQLException {
    try (var c = DriverManager.getConnection(SERVER + DATABASE + OPTIONS, "root", "lab");
        var statement = c.createStatement()) {
      statement.executeUpdate(sql);
    }
  }

  private static List<String> query(String sql) throws SQLException {
    var result = new ArrayList<String>();
    try (var c = DriverManager.getConnection(SERVER + DATABASE + OPTIONS, "root", "lab");
        var statement = c.createStatement();
        var rows = statement.executeQuery(sql)) {
      while (rows.next()) result.add(rows.getString(1));
    }
    return result;
  }
}
