package lab.db;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** The database restarts while the load goes on. Besides the load, connections in known states. */
class Restart {
  static String executing = "nothing", open = "nothing";

  static void run() throws Exception {
    int port = Load.port;
    var idle = Load.pool("idle", 5);
    System.setProperty("com.zaxxer.hikari.aliveBypassWindowMs", "3600000");
    var unchecked = Load.pool("unchecked", 5);
    var own = Load.pool("own", 2);

    var running =
        Thread.ofVirtual()
            .name("long-query")
            .start(() -> {
              try (var c = own.getConnection();
                  var s = c.createStatement()) {
                s.executeQuery(
                    "select count(*) from lab.fare a join lab.fare b on a.price + b.price < 0");
                executing = "no error";
              } catch (Exception e) {
                executing = Errors.line(e);
              }
            });
    var down = new CountDownLatch(1);
    var transaction =
        Thread.ofVirtual()
            .name("open-transaction")
            .start(() -> {
              try (var c = own.getConnection()) {
                c.setAutoCommit(false);
                c.createStatement().execute("insert into note values (1, 'not committed')");
                down.await();
                c.commit();
                open = "no error";
              } catch (Exception e) {
                open = Errors.line(e);
              }
            });
    Thread.sleep(700);
    Load.begin("restart");
    double begin = Load.now();
    if (Load.variant.equals("stop")) Mysql.docker("stop", "--time", "30", Mysql.NAME);
    else Mysql.docker("kill", Mysql.NAME);
    double stopped = Load.now();
    down.countDown();
    Mysql.docker("start", Mysql.NAME);
    Mysql.ready(port);
    double ready = Load.now();
    Load.begin("back");
    int idleBefore = idle.getHikariPoolMXBean().getIdleConnections();
    var checked = borrowAll(idle);
    var notChecked = borrowAll(unchecked);
    running.join();
    transaction.join();
    Thread.sleep(1600);
    Load.rate = 0;
    Load.begin("end");
    Thread.sleep(200);
    var evidence = new ArrayList<String>();
    evidence.add("a statement was running:         " + executing);
    evidence.add("a transaction was open, commit:  " + open);
    evidence.add("5 idle connections, checked:     " + checked);
    evidence.add("5 idle connections, not checked: " + notChecked);
    evidence.add("then the pool is full once more: " + full());
    Load.report(evidence);
    Load.value("ms to stop", Math.round(stopped - begin));
    Load.value("ms until MySQL answers again", Math.round(ready - begin));
    Load.value("idle in the pool while all 5 were dead", idleBefore);
    Load.value("errors of 5 idle, checked", errors(checked));
    Load.value("errors of 5 idle, not checked", errors(notChecked));
    Load.value(
        "rows of the open transaction",
        Mysql.value(port, "select count(*) from " + Load.db + ".note"));
    Load.recovery(ready);
  }

  static int errors(Map<String, Integer> answers) {
    return 5 - answers.getOrDefault("ok", 0);
  }

  /** Five threads at once, so that each one gets a different old connection. */
  static Map<String, Integer> borrowAll(HikariDataSource pool) throws Exception {
    var together = new CountDownLatch(5);
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var all = new ArrayList<Future<String>>();
      for (int i = 0; i < 5; i++)
        all.add(
            threads.submit(() -> {
              try (var c = pool.getConnection()) {
                together.countDown();
                together.await();
                c.createStatement().executeQuery("select 1");
                return "ok";
              } catch (Exception e) {
                together.countDown();
                return Errors.line(e);
              }
            }));
      var answers = new TreeMap<String, Integer>();
      for (var f : all) answers.merge(f.get(), 1, Integer::sum);
      return answers;
    }
  }

  /** Does the message of a later timeout still blame the restart? */
  static String full() throws Exception {
    var taken = new ArrayList<Connection>();
    try {
      for (int i = 0; i <= Load.POOL; i++) taken.add(Load.pool.getConnection());
      return "no error";
    } catch (Exception e) {
      return Errors.line(e);
    } finally {
      for (var c : taken) c.close();
    }
  }
}
