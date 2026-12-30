package lab.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The two tables of docker/init, in a database of our own. */
class Db {
  static final String NAME = "lesson_41";
  private static final String SERVER = "jdbc:mysql://127.0.0.1:13306/";
  static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";

  static String url() {
    return SERVER + NAME + OPTIONS;
  }

  /** Fresh tables, so ids start at 1 as they did when the golden samples were recorded. */
  static void reset(Path schema) throws Exception {
    var sql =
        new ArrayList<>(List.of("drop database if exists " + NAME, "create database " + NAME));
    for (var statement : Files.readString(schema).replaceAll("--.*", "").split(";"))
      if (statement.strip().startsWith("CREATE TABLE quotes_legacy."))
        sql.add(statement.strip().replace("quotes_legacy.", NAME + "."));
    if (sql.size() != 4) throw new IllegalStateException("two tables expected in schema.sql");
    execute(sql);
  }

  static void drop() {
    try {
      execute(List.of("drop database if exists " + NAME));
    } catch (SQLException e) {
      System.err.println("could not drop " + NAME + ": " + e.getMessage());
    }
  }

  private static void execute(List<String> statements) throws SQLException {
    try (var c = DriverManager.getConnection(SERVER + OPTIONS, "root", "lab");
        var s = c.createStatement()) {
      for (var sql : statements) s.execute(sql);
    }
  }
}
