package lab.bulk;

import com.mysql.cj.jdbc.JdbcStatement;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** LOAD DATA LOCAL into a temporary table, check, then merge. All on one connection. */
class Load {
  record Checked(long expected, long rows, long warnings, String first) {
    boolean clean() {
      return rows == expected && warnings == 0;
    }
  }

  static final long[] steps =
      new long[5]; // nanoseconds: load, check, merge, create and drop, make the text

  /**
   * Tab between fields, \N for NULL. A real program must also escape tab, newline and backslash.
   */
  static String line(Object... values) {
    var line = new StringBuilder();
    for (var value : values)
      line.append(line.isEmpty() ? "" : "\t").append(value == null ? "\\N" : value);
    return line.append('\n').toString();
  }

  static Checked load(Connection c, String table, String columns, String text, long expected)
      throws SQLException {
    try (var s = c.createStatement()) {
      s.unwrap(JdbcStatement.class)
          .setLocalInfileInputStream(
              new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
      long t0 = System.nanoTime();
      s.execute(
          "load data local infile 'stream' into table "
              + table
              + " character set utf8mb4 fields terminated by '\\t' lines terminated by '\\n' ("
              + columns
              + ")");
      long t1 = System.nanoTime();
      // before any other statement; getWarnings() would stop at max_error_count
      long warnings = Long.parseLong(Db.rows(s, "show count(*) warnings").getFirst());
      String first = "";
      if (warnings > 0)
        try (var r = s.executeQuery("show warnings limit 1")) {
          if (r.next()) first = r.getString("Message");
        }
      long rows = Long.parseLong(Db.rows(s, "select count(*) from " + table).getFirst());
      steps[0] += t1 - t0;
      steps[1] += System.nanoTime() - t1;
      return new Checked(expected, rows, warnings, first);
    }
  }

  /** The whole flow for the measurement. */
  static void flow(Connection c, String target, List<Fare> fares) throws SQLException {
    long t0 = System.nanoTime();
    try (var s = c.createStatement()) {
      s.execute("create temporary table staging like " + target);
      try {
        long t1 = System.nanoTime();
        var text = new StringBuilder(fares.size() * 90);
        for (var f : fares)
          text.append(
              line(
                  f.origin(),
                  f.destination(),
                  f.carrier(),
                  f.flightNo(),
                  f.price(),
                  f.currency(),
                  f.baggage(),
                  f.departAt(),
                  f.createdAt()));
        steps[4] += System.nanoTime() - t1;
        var checked = load(c, "staging", Fare.COLUMNS, text.toString(), fares.size());
        if (!checked.clean()) throw new IllegalStateException(checked.toString());
        long t2 = System.nanoTime();
        s.execute(
            "insert into %s (%s) select %s from staging"
                .formatted(target, Fare.COLUMNS, Fare.COLUMNS));
        long t3 = System.nanoTime();
        steps[2] += t3 - t2;
        steps[3] += t1 - t0 - t3;
      } finally {
        s.execute("drop temporary table staging"); // it would stay with the pooled connection
        steps[3] += System.nanoTime();
      }
    }
  }
}
