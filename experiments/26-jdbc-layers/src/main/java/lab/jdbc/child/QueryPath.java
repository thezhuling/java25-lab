package lab.jdbc.child;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * P4: one query, the stack where the driver writes to the socket and the stack while it waits for
 * the answer. Runs with either driver.
 */
public class QueryPath {
  public static void main(String[] args) throws Exception {
    Db.create();
    try (var pool = Db.pool("")) {
      var client = JdbcClient.create(pool);
      try (var c = pool.getConnection()) {
        System.out.println(
            "--- driver " + c.getMetaData().getDriverVersion().replaceFirst(" \\(.*", ""));
      }

      Wire.take();
      var city =
          client
              .sql("select city from airport where code = ?")
              .param("HKG")
              .query(String.class)
              .single();
      var command = Wire.take().getFirst();
      System.out.println("P4  answer: " + city + ". Outermost frame first, sending the query:");
      print("write", command.stack());

      // The real bottom of the stack: a thread dump of a query that takes a while, nothing of ours
      // is in the way below the driver.
      var query =
          Thread.ofPlatform()
              .name("query")
              .start(() -> client.sql("select sleep(?)").param(1).query(Integer.class).single());
      StackTraceElement[] waiting = {};
      for (int i = 0; i < 200 && query.isAlive(); i++) {
        Thread.sleep(5);
        waiting = query.getStackTrace();
        if (List.of(waiting).stream()
                .anyMatch(
                    f -> f.getClassName().equals("com.mysql.cj.protocol.ReadAheadInputStream"))
            && List.of(waiting).stream().anyMatch(f -> f.getMethodName().equals("executeQuery")))
          break;
      }
      System.out.println("P4  waiting for the answer:");
      print("read", List.of(waiting));
      query.join();
      long spec =
          java.util.stream.Stream.concat(command.stack().stream(), List.of(waiting).stream())
              .filter(f -> f.getClassName().matches("javax?\\.sql\\..*"))
              .count();
      System.out.println("P4  frames of java.sql or javax.sql in both stacks: " + spec);
    } finally {
      Db.drop();
    }
  }

  static void print(String side, List<StackTraceElement> stack) {
    for (var f : stack.reversed())
      System.out.printf(
          "    %s %-6s %s.%s:%d%n",
          side, layer(f.getClassName()), f.getClassName(), f.getMethodName(), f.getLineNumber());
  }

  static String layer(String c) {
    if (c.startsWith("lab.jdbc.child.Wire")) return "probe";
    if (c.startsWith("lab.")) return "app";
    if (c.startsWith("org.springframework.")) return "spring";
    if (c.startsWith("com.zaxxer.")) return "pool";
    if (c.startsWith("com.mysql.")) return "driver";
    return "jdk";
  }
}
