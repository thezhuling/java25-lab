package lab.db;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * A MySQL of our own, because this lesson restarts it. One container with a fixed name, only on
 * 127.0.0.1. No other container is ever touched.
 */
public class Mysql {
  public static final String NAME = "java25-lab-db35", LABEL = "java25-lab.lesson=35";
  public static final int PORT = Integer.getInteger("lab.port", 0);

  /** Direct connections of the operator. They must not hang when the database is down. */
  public static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true",
      ADMIN = OPTIONS + "&connectTimeout=500&socketTimeout=30000";

  public static int freePort() throws Exception {
    try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return s.getLocalPort();
    }
  }

  /** Synchronized with remove(), or a container could appear after the last remove(). */
  public static synchronized void create(int port) throws Exception {
    remove();
    docker(
        "run",
        "--detach",
        "--pull=never",
        "--name",
        NAME,
        "--label",
        LABEL,
        "--env",
        "MYSQL_ROOT_PASSWORD=lab",
        "--publish",
        "127.0.0.1:" + port + ":3306",
        "mysql:8.4",
        "--character-set-server=utf8mb4",
        "--innodb-flush-log-at-trx-commit=2",
        "--skip-log-bin");
  }

  /** Removes the container and its anonymous volume, but only when the label says it is ours. */
  public static synchronized void remove() throws Exception {
    var ours = docker("ps", "-aq", "--filter", "name=^" + NAME + "$", "--filter", "label=" + LABEL);
    if (!ours.isBlank()) docker("rm", "--force", "--volumes", NAME);
  }

  public static String docker(String... arguments) throws Exception {
    var command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(arguments));
    var p = new ProcessBuilder(command).redirectErrorStream(true).start();
    var out = new String(p.getInputStream().readAllBytes()).trim();
    if (p.waitFor() != 0) throw new IllegalStateException(String.join(" ", command) + ": " + out);
    return out;
  }

  /** Waits until a query is answered. Returns System.nanoTime() of that moment. */
  public static long ready(int port) throws Exception {
    for (long end = System.nanoTime() + 90_000_000_000L; System.nanoTime() < end; ) {
      try {
        value(port, "select 1");
        return System.nanoTime();
      } catch (SQLException e) {
        Thread.sleep(20);
      }
    }
    throw new IllegalStateException("MySQL did not come up\n" + docker("logs", NAME));
  }

  public static Connection open(int port) throws SQLException {
    return DriverManager.getConnection(
        "jdbc:mysql://127.0.0.1:" + port + "/" + ADMIN, "root", "lab");
  }

  public static void sql(int port, String... statements) throws SQLException {
    try (var c = open(port);
        var s = c.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }

  /** All rows, the columns separated by a space. */
  public static List<String> rows(int port, String query) throws SQLException {
    try (var c = open(port);
        var s = c.createStatement();
        var r = s.executeQuery(query)) {
      var rows = new ArrayList<String>();
      while (r.next()) {
        var row = new StringBuilder();
        for (int i = 1; i <= r.getMetaData().getColumnCount(); i++)
          row.append(i == 1 ? "" : " ").append(r.getString(i));
        rows.add(row.toString());
      }
      return rows;
    }
  }

  public static String value(int port, String query) throws SQLException {
    return rows(port, query).getFirst();
  }

  /** What the operator sees of one application: its connections, locks and longest statement. */
  public static List<String> processlist(int port, String db) throws SQLException {
    var seen = new ArrayList<String>();
    seen.add(
        "processlist: "
            + rows(
                port,
                "select concat(count(*), ' x ', command, if(command = 'Sleep', '', concat(' (',"
                    + " any_value(coalesce(state, '')), ')')), ' for ', min(time), ' to ',"
                    + " max(time), ' s') from performance_schema.processlist where db = '"
                    + db
                    + "' group by command, if(command = 'Sleep', '', state) order by 1"));
    seen.add(
        "open transactions "
            + value(
                port,
                "select count(*) from information_schema.innodb_trx t join"
                    + " performance_schema.processlist p on p.id = t.trx_mysql_thread_id where"
                    + " p.db = '"
                    + db
                    + "'")
            + ", waiting for a row lock "
            + value(
                port,
                "select count(distinct w.requesting_engine_transaction_id) from"
                    + " performance_schema.data_lock_waits w join performance_schema.threads t on"
                    + " t.thread_id = w.requesting_thread_id where t.processlist_db = '"
                    + db
                    + "'"));
    seen.add(
        "longest statement now: "
            + rows(
                port,
                "select concat(round(s.timer_wait / 1e9), ' ms, ', left(s.sql_text, 60)) from"
                    + " performance_schema.events_statements_current s join"
                    + " performance_schema.threads t using (thread_id) where t.processlist_db = '"
                    + db
                    + "' and s.end_event_id is null order by s.timer_wait desc limit 1"));
    seen.add(
        "most rows examined by a finished statement: "
            + rows(
                port,
                "select concat(s.rows_examined, ' in ', round(s.timer_wait / 1e9), ' ms, ',"
                    + " left(s.sql_text, 60)) from performance_schema.events_statements_history s"
                    + " join performance_schema.threads t using (thread_id) where t.processlist_db"
                    + " = '"
                    + db
                    + "' order by s.rows_examined desc limit 1"));
    return seen;
  }
}
