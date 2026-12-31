package lab.upgrade;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Experiment 1: one borrowed connection, only the object that does the quoting changes. */
class Quoting {
  /** The space at the end matters, "--" starts a comment only when one follows. */
  static final String ATTACK = "\\' OR 1=1 -- ";

  static final String NO_ESCAPES = "sql_mode=concat(@@sql_mode,',NO_BACKSLASH_ESCAPES')";

  interface Quoter {
    String quote(String value) throws SQLException;
  }

  record Place(String name, Quoter quoter) {}

  static void run() throws Exception {
    Db.create();
    try (var pool = Db.pool();
        var borrowed = pool.getConnection();
        var statement = borrowed.createStatement()) {
      var driver = borrowed.unwrap(Connection.class);
      Main.title("experiment 1: enquoteLiteral, input " + show(ATTACK));
      System.out.println(
          "driver says JDBC "
              + driver.getMetaData().getJDBCMajorVersion()
              + "."
              + driver.getMetaData().getJDBCMinorVersion()
              + ", "
              + driver.getMetaData().getDriverVersion().replaceAll(" \\(.*", ""));
      var places =
          List.of(
              new Place("Connection of the driver", driver::enquoteLiteral),
              new Place("Connection of the pool", borrowed::enquoteLiteral),
              new Place("Statement of the pool", statement::enquoteLiteral));
      // binary collation, so that only the exact value is equal
      Db.execute(
          borrowed,
          "create table account (id int auto_increment primary key,"
              + " owner varchar(40) character set utf8mb4 collate utf8mb4_bin)",
          "insert into account (owner) values ('alice'), ('bob'), ('carol')");
      System.out.println("P1 3 rows, none of them has this owner");
      for (var place : places) lookup("P1", borrowed, place, ATTACK);
      bound("P1", borrowed, ATTACK);

      Main.title("the value is stored now: every correct query finds exactly 1 row");
      var values = List.of(ATTACK, "O'Brien", "C:\\new", "abc\\", "'x'");
      for (var value : values) insert(borrowed, value);
      for (var value : values) {
        var id = value.equals(ATTACK) ? "P2" : "P3";
        System.out.println(id + " value " + show(value));
        for (var place : places.subList(0, 2)) lookup(id, borrowed, place, value);
        bound(id, borrowed, value);
      }

      Main.title("NO_BACKSLASH_ESCAPES in the URL, the driver knows");
      try (var strictPool = Db.pool("&sessionVariables=" + NO_ESCAPES);
          var strict = strictPool.getConnection()) {
        lookup(
            "P4",
            strict,
            new Place(places.get(0).name, strict.unwrap(Connection.class)::enquoteLiteral),
            ATTACK);
        lookup("P4", strict, new Place(places.get(1).name, strict::enquoteLiteral), ATTACK);
        bound("P4", strict, ATTACK);
      }

      Main.title("identifiers, and the same class file on 25");
      for (var name : List.of("owner", "order")) {
        System.out.println(
            "P5 "
                + name
                + ": enquoteIdentifier driver "
                + tried(() -> driver.enquoteIdentifier(name, false))
                + ", pool Connection "
                + tried(() -> borrowed.enquoteIdentifier(name, false))
                + ", pool Statement "
                + tried(() -> statement.enquoteIdentifier(name, false)));
        System.out.println(
            "P5 "
                + name
                + ": isSimpleIdentifier driver "
                + tried(() -> "" + driver.isSimpleIdentifier(name))
                + ", pool Connection "
                + tried(() -> "" + borrowed.isSimpleIdentifier(name)));
      }
      for (var jdk : List.of(Child.OLD, Child.NEW))
        Child.main(jdk, List.of(), QuotingChild.class)
            .answers()
            .forEach(l -> System.out.println("P5 " + l));

      // last, because the connection keeps it
      Main.title("NO_BACKSLASH_ESCAPES set by a statement, the driver does not notice");
      Db.execute(borrowed, "set session " + NO_ESCAPES);
      for (var place : places.subList(0, 2)) lookup("P4", borrowed, place, ATTACK);
      bound("P4", borrowed, ATTACK);
    } finally {
      Db.drop();
    }
  }

  static void insert(Connection c, String owner) throws SQLException {
    try (var insert = c.prepareStatement("insert into account (owner) values (?)")) {
      insert.setString(1, owner);
      insert.executeUpdate();
    }
  }

  private static void lookup(String id, Connection c, Place place, String value)
      throws SQLException {
    var literal = place.quoter.quote(value);
    System.out.printf(
        "%s   %-25s %-22s rows %-13s MySQL reads %s%n",
        id,
        place.name,
        show(literal),
        query(c, "select count(*) from account where owner = " + literal),
        query(c, "select " + literal));
  }

  private static void bound(String id, Connection c, String value) throws SQLException {
    try (var rows = c.prepareStatement("select count(*) from account where owner = ?");
        var echo = c.prepareStatement("select ?")) {
      rows.setString(1, value);
      echo.setString(1, value);
      System.out.printf(
          "%s   %-25s %-22s rows %-13s MySQL reads %s%n",
          id, "parameter", "", first(rows.executeQuery()), first(echo.executeQuery()));
    }
  }

  private static String query(Connection c, String sql) {
    try (var s = c.createStatement()) {
      return first(s.executeQuery(sql));
    } catch (SQLException e) {
      return e.getClass().getSimpleName().contains("Syntax") ? "syntax error" : e.toString();
    }
  }

  private static String first(java.sql.ResultSet rows) throws SQLException {
    rows.next();
    var value = rows.getObject(1);
    // once the driver knows the mode, it sends the parameter as bytes
    if (value instanceof byte[] bytes) return show(new String(bytes)) + " as bytes";
    return value instanceof String s ? show(s) : value + "";
  }

  interface Call {
    String get() throws SQLException;
  }

  static String tried(Call call) {
    try {
      return call.get();
    } catch (SQLException | LinkageError e) {
      return e.getClass().getSimpleName() + " (" + e.getMessage() + ")";
    }
  }

  static String show(String s) {
    return "[" + s.replace("\n", "<newline>") + "]";
  }
}
