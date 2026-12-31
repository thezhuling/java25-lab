package lab.upgrade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;

/// Checks the two files in `exercise`.
///
/// ```bash
/// LAB_CHECK=experiments/44-jdk27-upgrade/exercise bin/lesson 44-jdk27-upgrade
/// ```
class ExerciseCheck {
  private static final List<String> ITEMS =
      List.of(
          "samples",
          "final fields",
          "Unsafe",
          "default GC",
          "object headers",
          "preview code",
          "AOT cache");
  private static boolean passed = true;

  static boolean run(Path exercise) throws Exception {
    var classes = Files.createTempDirectory("lab-44");
    Db.create();
    try (var pool = Db.pool();
        var c = pool.getConnection()) {
      search(exercise.resolve("AccountSearch.java"), classes, c);
    } catch (Exception e) {
      check("the check of AccountSearch ran to its end", false, "" + e);
    } finally {
      Child.delete(classes);
      Db.drop();
    }
    checklist(exercise.resolve("upgrade-checklist.md"));
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE NOT PASSED");
    return passed;
  }

  private static void check(String what, boolean ok, String detail) {
    passed &= ok;
    System.out.println((ok ? "PASS " : "FAIL ") + what + (ok ? "" : ": " + detail));
  }

  interface Search {
    List<Integer> ids(String owner, String sortBy) throws Exception;
  }

  private static void search(Path source, Path classes, Connection c) throws Exception {
    int result =
        ToolProvider.getSystemJavaCompiler()
            .run(null, System.out, System.out, "-d", classes.toString(), source.toString());
    if (result != 0) throw new IllegalStateException("AccountSearch.java does not compile");
    try (var loader = new java.net.URLClassLoader(new java.net.URL[] {classes.toUri().toURL()})) {
      var method =
          loader
              .loadClass("AccountSearch")
              .getMethod("ids", Connection.class, String.class, String.class);
      Search search =
          (owner, sortBy) -> {
            try {
              @SuppressWarnings("unchecked")
              var ids = (List<Integer>) method.invoke(null, c, owner, sortBy);
              return ids;
            } catch (java.lang.reflect.InvocationTargetException e) {
              throw e.getCause() instanceof Exception x ? x : e;
            }
          };
      Db.execute(
          c,
          "create table account (id int primary key,"
              + " owner varchar(40) character set utf8mb4 collate utf8mb4_bin,"
              + " balance int, secret int)",
          "insert into account values (1,'alice',30,2),(2,'alice',10,3),(3,'alice',20,1),(4,'bob',5,4)");
      expect(search, "the attack finds nothing", Quoting.ATTACK, "id", List.of());
      expect(search, "sorted by id", "alice", "id", List.of(1, 2, 3));
      expect(search, "sorted by balance", "alice", "balance", List.of(2, 3, 1));
      int id = 10;
      for (var value : List.of(Quoting.ATTACK, "C:\\new", "'x'")) {
        try (var insert = c.prepareStatement("insert into account values (?, ?, 0, 0)")) {
          insert.setInt(1, ++id);
          insert.setString(2, value);
          insert.executeUpdate();
        }
        expect(search, "stored owner " + Quoting.show(value), value, "id", List.of(id));
      }
      for (var column : List.of("secret", "balance desc", "nope")) {
        String seen;
        try {
          seen = "no exception, " + search.ids("alice", column);
        } catch (Exception e) {
          seen = e.getClass().getSimpleName();
        }
        check(
            "sort by \"" + column + "\" is refused with IllegalArgumentException",
            seen.equals("IllegalArgumentException"),
            seen);
      }
    }
  }

  private static void expect(
      Search search, String what, String owner, String sortBy, List<Integer> ids) {
    String seen;
    try {
      seen = "" + search.ids(owner, sortBy);
    } catch (Exception e) {
      seen = e instanceof SQLException ? "SQLException " + e.getMessage() : "" + e;
    }
    check(what + ": " + ids, seen.equals("" + ids), seen);
  }

  private static void checklist(Path file) throws Exception {
    var text = Files.readString(file);
    for (var item : ITEMS) {
      var cells = new ArrayList<String>();
      for (var line : text.lines().filter(l -> l.startsWith("| " + item + " |")).toList())
        // a pipe inside a command is written \|
        for (var cell : line.split("(?<!\\\\)\\|")) cells.add(cell.strip());
      var filled = cells.size() >= 5 && cells.subList(2, 5).stream().noneMatch(String::isEmpty);
      check(
          "checklist, " + item + ": command, result and who",
          filled && cells.get(2).contains("`"),
          filled ? "the command belongs in backquotes" : "not filled in");
    }
    check(
        "no home directory in the checklist, this repository is public",
        !text.contains("/Users/") && !text.contains("/home/"),
        "write $LAB_NEWER_JDK instead");
  }
}
