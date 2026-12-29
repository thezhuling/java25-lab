package lab.shutdown;

import java.nio.file.Path;

/// Rolling restarts behind Nginx, probes and structured logs. Needs Docker for Nginx.
///
/// ```
/// bin/lesson 36-logs-probes-shutdown
/// LAB_SMALL=1 bin/lesson 36-logs-probes-shutdown
/// LAB_PART=logs bin/lesson 36-logs-probes-shutdown
/// LAB_CHECK=modern/target/modern.jar bin/lesson 36-logs-probes-shutdown
/// ```
///
/// LAB_SMALL is one round instead of three. LAB_PART is one of rolling, probes, logs.
class Main {
  static final boolean SMALL = "1".equals(System.getenv("LAB_SMALL"));

  static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("app")) {
      App.main(args);
      return;
    }
    if (args.length > 0 && args[0].equals("suppliers")) {
      new Suppliers(Integer.parseInt(args[1]));
      return;
    }
    long t = System.nanoTime();
    var check = System.getenv("LAB_CHECK");
    int exit = 0;
    if (check != null) exit = ModernCheck.run(Path.of(check).toAbsolutePath());
    else {
      var part = System.getenv().getOrDefault("LAB_PART", "all");
      if (part.equals("all") || part.equals("logs")) Logs.run();
      if (part.equals("all") || part.equals("probes")) Probes.run();
      if (part.equals("all") || part.equals("rolling")) Rolling.run(SMALL ? 1 : 3);
    }
    System.out.printf("%ntotal %.0f s%n", (System.nanoTime() - t) / 1e9);
    System.exit(exit);
  }
}
