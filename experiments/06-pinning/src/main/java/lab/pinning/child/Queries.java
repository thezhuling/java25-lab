package lab.pinning.child;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * n virtual threads, each with a connection of its own, run SELECT SLEEP. Results start with "R ".
 */
public class Queries {
  static final String URL =
      "jdbc:mysql://127.0.0.1:13306/?useSSL=false&allowPublicKeyRetrieval=true";

  /** threads, sleep in ms, warm-up runs, measured runs */
  public static void main(String[] a) throws Exception {
    int n = Integer.parseInt(a[0]);
    var connections = new ArrayList<Connection>();
    try {
      for (int i = 0; i < n; i++) connections.add(DriverManager.getConnection(URL, "root", "lab"));
      System.out.println(
          "R info JDK "
              + Runtime.version()
              + ", "
              + connections.get(0).getMetaData().getDriverVersion());
      for (int i = 0; i < Integer.parseInt(a[2]); i++) run(connections, 5);
      for (int i = 0; i < Integer.parseInt(a[3]); i++)
        System.out.printf("R ms %.0f%n", run(connections, Integer.parseInt(a[1])));
    } finally {
      for (var c : connections) c.close();
    }
  }

  static double run(List<Connection> connections, int sleepMs) throws Exception {
    String sql = "SELECT SLEEP(" + sleepMs / 1000.0 + ")";
    var results = new ArrayList<Future<Integer>>();
    long t = System.nanoTime();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var c : connections)
        results.add(
            executor.submit(() -> {
              try (var s = c.createStatement();
                  var rs = s.executeQuery(sql)) {
                rs.next();
                return rs.getInt(1);
              }
            }));
    }
    double ms = (System.nanoTime() - t) / 1e6;
    for (var r : results)
      if (r.get() != 0) throw new IllegalStateException("SLEEP was interrupted");
    return ms;
  }
}
