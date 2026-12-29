package lab.bulk;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 3000 rows, row 1501 is bad. Values are strings, as they come out of a file. */
class BadData {
  static final String TABLE =
      "create table lesson_33.%s (id bigint not null primary key, flight_no varchar(8) not null,"
          + " price decimal(10,2) null, baggage varchar(32) null)";
  static final String INSERT =
      "insert into bad (id, flight_no, price, baggage) values (?, ?, ?, ?)";
  static final int ROWS = 3000, BAD = 1500, BATCH = 1000;
  static final Map<String, Object[]> CASES = new LinkedHashMap<>();

  static {
    CASES.put("nothing wrong, NULL as \\N", new Object[] {"1501", "F1501", null, null});
    CASES.put("id twice in the file", new Object[] {"7", "F1501", "9.00", null});
    CASES.put("id already in the target", new Object[] {"999999", "F1501", "9.00", null});
    CASES.put("flight_no too long", new Object[] {"1501", "F1501TOOLONG", "9.00", null});
    CASES.put("price is abc", new Object[] {"1501", "F1501", "abc", null});
    CASES.put("price is an empty string", new Object[] {"1501", "F1501", "", null});
    CASES.put("baggage is an empty string", new Object[] {"1501", "F1501", "9.00", ""});
  }

  static List<Object[]> rows(Object[] special) {
    var rows = new ArrayList<Object[]>();
    for (int i = 1; i <= ROWS; i++) rows.add(new Object[] {"" + i, "F" + i, "100.00", "20kg"});
    rows.set(BAD, special);
    return rows;
  }

  static void run() throws Exception {
    Db.sql(TABLE.formatted("bad"));
    var options = Map.of("rewriteBatchedStatements", "true", "allowLoadLocalInfile", "true");
    try (var pool = Db.pool(1, options)) {
      System.out.println("\nP7  LOAD DATA LOCAL, 3000 rows, row 1501 is special; target has 1 row");
      for (var c : CASES.entrySet()) load(pool, c.getKey(), rows(c.getValue()));
      System.out.println("\nP8  JdbcTemplate batch, rewrite on, a transaction per 1000 rows");
      for (var c : CASES.entrySet())
        System.out.printf(
            "    %-28s %s%n", c.getKey(), batches(pool, rows(c.getValue()), BATCH, true));
      System.out.println("P8  price is abc, other ways to do it");
      var bad = rows(CASES.get("price is abc"));
      System.out.println(
          "    all 3000 in one transaction:                " + batches(pool, bad, ROWS, true));
      var one = bad.subList(1000, 2000);
      System.out.println(
          "    1000 rows, no transaction, rewrite on:      " + batches(pool, one, BATCH, false));
      try (var off = Db.pool(1, Map.of("rewriteBatchedStatements", "false"))) {
        System.out.println(
            "    1000 rows, no transaction, rewrite off:     " + batches(off, one, BATCH, false));
        System.out.println(
            "    1000 rows, in a transaction, rewrite off:   " + batches(off, one, BATCH, true));
      }
      var small = Map.of("rewriteBatchedStatements", "true", "maxAllowedPacket", "65536");
      try (var split = Db.pool(1, small)) {
        var before = Db.sent(split, 1, false);
        String result = batches(split, bad, ROWS, false);
        System.out.printf(
            "    all 3000, no transaction, rewrite on, packets of 64 KB, %d INSERTs: ids %s stay;"
                + " %s%n",
            Db.sent(split, 1, true).minus(before).inserts(),
            Db.value(
                "select concat(min(id), ' to ', max(id)) from lesson_33.bad where id < 999999"),
            result);
      }
    }
  }

  static void reset() {
    Db.sql(
        "truncate table lesson_33.bad",
        "insert into lesson_33.bad values (999999, 'OLD', 1.00, 'OLD')");
  }

  static void load(javax.sql.DataSource pool, String name, List<Object[]> rows) throws Exception {
    reset();
    var text = new StringBuilder();
    for (var row : rows) text.append(Load.line(row));
    try (var c = pool.getConnection();
        var s = c.createStatement()) {
      s.execute("create temporary table staging like bad");
      try {
        var checked =
            Load.load(c, "staging", "id, flight_no, price, baggage", text.toString(), ROWS);
        var stored =
            Db.rows(
                s,
                "select concat('flight_no=', flight_no, ' price=', coalesce(price, 'NULL'), '"
                    + " baggage=', coalesce(concat('\"', baggage, '\"'), 'NULL')) from staging"
                    + " where flight_no like 'F1501%'");
        System.out.printf(
            "    %-28s %d rows, %d warnings %s%n    %-28s staged: %s%n",
            name, checked.rows(), checked.warnings(), checked.first(), "", stored);
        String merged = "not merged, the check stopped it";
        if (checked.clean())
          try {
            merged =
                "PASSED THE CHECK, merged "
                    + s.executeUpdate("insert into bad select * from staging");
          } catch (SQLException e) {
            merged = "PASSED THE CHECK, the merge fails: " + e.getMessage();
          }
        System.out.printf("    %-28s %s; new rows in the target: %s%n", "", merged, added());
      } finally {
        s.execute("drop temporary table staging");
      }
    }
  }

  static String added() {
    return Db.value("select count(*) - 1 from lesson_33.bad");
  }

  static String batches(
      javax.sql.DataSource pool, List<Object[]> rows, int batch, boolean transaction) {
    reset();
    var jdbc = new JdbcTemplate(pool);
    var tx = new TransactionTemplate(new JdbcTransactionManager(pool));
    String result = "no exception";
    try {
      for (int from = 0; from < rows.size(); from += batch) {
        var part = rows.subList(from, Math.min(rows.size(), from + batch));
        if (transaction) tx.executeWithoutResult(_ -> jdbc.batchUpdate(INSERT, part));
        else jdbc.batchUpdate(INSERT, part);
      }
    } catch (DataAccessException e) {
      result = e.getClass().getSimpleName() + ", " + root(e).getMessage();
      if (e.getCause() instanceof BatchUpdateException b)
        result +=
            ", %d of %d marked as failed"
                .formatted(
                    Arrays.stream(b.getUpdateCounts())
                        .filter(n -> n == Statement.EXECUTE_FAILED)
                        .count(),
                    b.getUpdateCounts().length);
    }
    String baggage =
        Db.value("select count(*) from lesson_33.bad where baggage = ''").equals("0")
            ? ""
            : ", one of them with an empty string in baggage";
    return added() + " rows stay" + baggage + "; " + result;
  }

  static Throwable root(Throwable e) {
    while (e.getCause() != null && e.getCause() != e) e = e.getCause();
    return e;
  }
}
