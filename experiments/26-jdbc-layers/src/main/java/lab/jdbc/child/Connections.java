package lab.jdbc.child;

import com.mysql.cj.jdbc.JdbcConnection;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/** P6 to P9 with the current driver. Lines that start with "-" had no prediction. */
public class Connections {
  static final String STATE =
      "select connection_id() id, @@autocommit autocommit, @@transaction_isolation isolation,"
          + " @@transaction_read_only read_only, database() db, @@group_concat_max_len session_var,"
          + " @note user_var";

  public static void main(String[] args) throws Exception {
    Db.create();
    try {
      prepared();
      reset();
      unwrap();
    } finally {
      Db.drop();
    }
  }

  // --- where a statement is prepared

  static void prepared() throws Exception {
    System.out.println("\n--- where is a prepared statement prepared?");
    try (var pool = Db.pool("")) {
      var client = JdbcClient.create(pool);
      long before = prepares(pool);
      Wire.take();
      var rows =
          client
              .sql("select id from airport where code = ?")
              .param("x' or '1'='1")
              .query(Integer.class)
              .list();
      var sent = Wire.take();
      System.out.println("P6  default, one query: " + sent);
      System.out.println(
          "P6  rows: " + rows.size() + ", Com_stmt_prepare +" + (prepares(pool) - before));
      Thread.sleep(700);
      Wire.take();
      client.sql("select id from airport where code = ?").param("HKG").query(Integer.class).list();
      System.out.println("-   the same after 700 ms of rest: " + names(Wire.take()));
    }
    for (var options :
        List.of("", "&useServerPrepStmts=true", "&useServerPrepStmts=true&cachePrepStmts=true")) {
      try (var pool = Db.pool(options)) {
        var client = JdbcClient.create(pool);
        String type;
        try (var c = pool.getConnection();
            var s = c.prepareStatement("select 1")) {
          type =
              s.getClass().getSimpleName()
                  + " around "
                  + s.unwrap(PreparedStatement.class).getClass().getSimpleName();
        }
        long before = prepares(pool);
        Wire.take();
        for (var code : List.of("HKG", "TPE"))
          client
              .sql("select id from airport where code = ?")
              .param(code)
              .query(Integer.class)
              .list();
        var sent = Wire.take();
        System.out.println(
            "P7  "
                + (options.isEmpty() ? "default" : options.substring(1))
                + ", two queries: "
                + names(sent));
        System.out.println("      " + type + ", Com_stmt_prepare +" + (prepares(pool) - before));
      }
    }
  }

  static long prepares(HikariDataSource pool) throws SQLException {
    try (var c = pool.getConnection();
        var s = c.createStatement();
        var r = s.executeQuery("show session status like 'Com_stmt_prepare'")) {
      r.next();
      return r.getLong(2);
    }
  }

  static List<String> names(List<Wire.Command> commands) {
    return commands.stream().map(Wire.Command::name).toList();
  }

  // --- what the pool resets when a connection comes back

  interface Change {
    void on(Connection c) throws Exception;
  }

  static void reset() throws Exception {
    System.out.println("\n--- what is reset when a connection goes back to the pool");
    leak(
        "P8  changed through JDBC",
        c -> {
          c.setAutoCommit(false);
          try (var s = c.createStatement()) {
            s.executeUpdate("insert into airport (code, city) values ('NRT', 'Tokyo')");
          }
          c.setReadOnly(true);
          c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
          c.setNetworkTimeout(Runnable::run, 12_345);
        });
    leak("P8  setCatalog", c -> c.setCatalog("information_schema"));
    leak(
        "P8  changed with SQL",
        c -> {
          try (var s = c.createStatement()) {
            s.execute("set session group_concat_max_len = 4096");
            s.execute("set @note = 'left behind'");
            s.execute("set session transaction isolation level read uncommitted");
            s.execute("create temporary table scratch (id int)");
          }
        });
    leak(
        "-   set autocommit = 0 with SQL",
        c -> {
          try (var s = c.createStatement()) {
            s.execute("set autocommit = 0");
          }
        });
    lostInsert();
    leak(
        "P9  isolation level changed on unwrap(Connection.class)",
        c ->
            c.unwrap(Connection.class)
                .setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE));
  }

  /** The driver keeps its own copy of autocommit, so nobody notices. */
  static void lostInsert() throws Exception {
    try (var pool = Db.pool("")) {
      try (var c = pool.getConnection();
          var s = c.createStatement()) {
        s.execute("set autocommit = 0");
      }
      try (var c = pool.getConnection()) {
        System.out.println(
            "      next borrower: getAutoCommit() says "
                + c.getAutoCommit()
                + ", @@autocommit is "
                + state(c).get("autocommit"));
      }
      int inserted =
          JdbcClient.create(pool)
              .sql("insert into airport (code, city) values ('ICN', 'Seoul')")
              .update();
      System.out.println(
          "      its insert without a transaction: "
              + inserted
              + " row, seen by the pool: "
              + state(pool).get("rows")
              + " rows in total");
    }
    try (var pool = Db.pool("")) {
      System.out.println(
          "      after the pool was closed, seen by a new one: "
              + state(pool).get("rows")
              + " rows");
    }
  }

  static void leak(String what, Change change) throws Exception {
    try (var pool = Db.pool("")) {
      Map<String, String> before = state(pool), dirty;
      try (var c = pool.getConnection()) {
        change.on(c);
        dirty = state(c);
        Wire.take();
      }
      var onClose = Wire.take();
      var after = state(pool);
      System.out.println(
          what
              + ", the next borrower has the same connection: "
              + before.get("id").equals(after.get("id")));
      for (var key : before.keySet())
        if (!before.get(key).equals(dirty.get(key)))
          System.out.printf(
              "      %-16s %s -> %s, after return %s   %s%n",
              key,
              before.get(key),
              dirty.get(key),
              after.get(key),
              after.get(key).equals(before.get(key)) ? "reset" : "LEAKED");
      System.out.println("      sent by close(): " + onClose);
    }
  }

  static Map<String, String> state(HikariDataSource pool) throws SQLException {
    try (var c = pool.getConnection()) {
      return state(c);
    }
  }

  static Map<String, String> state(Connection c) throws SQLException {
    var out = new LinkedHashMap<String, String>();
    try (var s = c.createStatement()) {
      try (var r = s.executeQuery(STATE)) {
        r.next();
        for (int i = 1; i <= r.getMetaData().getColumnCount(); i++)
          out.put(r.getMetaData().getColumnLabel(i), String.valueOf(r.getString(i)));
      }
      try (var r = s.executeQuery("select count(*) from lesson_26.airport")) {
        r.next();
        out.put("rows", r.getString(1));
      }
      try (var r = s.executeQuery("select count(*) from lesson_26.scratch")) {
        out.put("temporary table", "there");
      } catch (SQLException e) {
        out.put("temporary table", "none");
      }
    }
    out.put("getAutoCommit()", String.valueOf(c.getAutoCommit()));
    out.put("network timeout", String.valueOf(c.getNetworkTimeout()));
    return out;
  }

  // --- who is who

  static void unwrap() throws Exception {
    System.out.println("\n--- unwrap");
    try (var pool = Db.pool("")) {
      try (var c = pool.getConnection()) {
        System.out.println("P9  pool.getConnection():         " + c.getClass().getName());
        System.out.println(
            "P9  unwrap(Connection.class):     " + c.unwrap(Connection.class).getClass().getName());
        System.out.println(
            "-   unwrap(JdbcConnection.class): "
                + c.unwrap(JdbcConnection.class).getClass().getName());
      }
      var inCallback =
          new JdbcTemplate(pool)
              .execute(
                  (ConnectionCallback<String>)
                      c ->
                          c.getClass().getName()
                              + ", unwrap(Connection.class): "
                              + c.unwrap(Connection.class).getClass().getName());
      System.out.println("-   JdbcTemplate callback:        " + inCallback);
    }
    for (int rest : new int[] {0, 700})
      try (var pool = Db.pool("")) {
        var before = state(pool).get("id");
        try (var c = pool.getConnection()) {
          c.unwrap(Connection.class).close();
        }
        Thread.sleep(rest);
        System.out.println(
            (rest == 0 ? "P9  " : "-   ")
                + "physical connection closed by the borrower, next borrower after "
                + rest
                + " ms:");
        for (int i = 1; i <= 2; i++) {
          try {
            System.out.println(
                "      query "
                    + i
                    + ": ok, "
                    + (state(pool).get("id").equals(before) ? "the same" : "a new")
                    + " connection");
          } catch (SQLException e) {
            System.out.println(
                "      query "
                    + i
                    + ": "
                    + e.getClass().getSimpleName()
                    + ", SQLState "
                    + e.getSQLState()
                    + ", "
                    + e.getMessage());
          }
        }
      }
  }
}
