package lab.db;

import java.sql.DriverManager;

/** The connection breaks during COMMIT, once before MySQL got it and once after. */
class Commit {
  public static void main(String[] args) throws Exception {
    int port = Integer.parseInt(args[0]);
    try (var proxy = new Proxy(port)) {
      for (var how : new Proxy.Commit[] {Proxy.Commit.CUT_BEFORE, Proxy.Commit.CUT_AFTER}) {
        Mysql.sql(port, "delete from app_commit.note");
        proxy.commit = Proxy.Commit.PASS;
        String client;
        try (var c =
            DriverManager.getConnection(
                "jdbc:mysql://127.0.0.1:" + proxy.port() + "/app_commit" + Mysql.OPTIONS,
                "root",
                "lab")) {
          c.setAutoCommit(false);
          c.createStatement().execute("insert into note values (1, 'paid')");
          proxy.commit = how;
          c.commit();
          client = "no error";
        } catch (Exception e) {
          client = Errors.line(e);
        }
        Thread.sleep(300);
        var rows = Mysql.value(port, "select count(*) from app_commit.note");
        var what = how == Proxy.Commit.CUT_BEFORE ? "COMMIT lost" : "answer to COMMIT lost";
        System.out.println("V " + what + ", client|" + client);
        System.out.println("V " + what + ", rows in MySQL|" + rows);
      }
    }
    System.out.println("R done");
    System.exit(0);
  }
}
