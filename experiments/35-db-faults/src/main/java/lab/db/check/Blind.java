package lab.db.check;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;
import lab.db.Mysql;

/** Five faults in a random order, each only by what an operator can see from outside. */
public class Blind {
  static final List<String> FAULTS = List.of("leak", "hold", "slow", "lock", "restart");
  static final int FAULT_S = 6, RATE = 120;
  static final String NAMES =
      "leak = connections are borrowed and not returned, hold = transactions keep a connection"
          + " while they do something else, slow = a SELECT is slow, lock = rows are locked by"
          + " somebody else, restart = MySQL was restarted";
  static final Pattern EXCEPTION =
      Pattern.compile("(?m)^(?:Caused by: )?(?:[a-z]\\w*\\.)+([A-Z][\\w$]*)(: .*)?$");

  record Answer(double end, Modern.Answer answer) {}

  static final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
  static volatile int rate;

  static List<String> order(String seed) {
    var order = new ArrayList<>(FAULTS);
    Collections.shuffle(order, new Random(Long.parseLong(seed)));
    return order;
  }

  static int show(Path jar, int mysql, String wanted) throws Exception {
    var seed = wanted.equals("1") ? "" + (1000 + new Random().nextInt(9000)) : wanted;
    ModernCheck.tables(mysql, 20_000, null);
    try (var modern = new Modern(jar, mysql)) {
      Thread.ofPlatform().daemon().start(() -> load(modern));
      rate = RATE;
      Thread.sleep(4000);
      int label = 'A';
      for (var fault : order(seed)) one(modern, mysql, fault, (char) label++);
      rate = 0;
    }
    System.out.println("\nWhich is which? " + NAMES);
    System.out.println(
        "LAB_BLIND=" + seed + " LAB_GUESS=your,five,words,in,order bin/lesson 35-db-faults");
    return 0;
  }

  static void one(Modern modern, int mysql, String fault, char label) throws Exception {
    System.out.printf(
        "%n== %c: something is wrong for %d s, %d requests per second%n", label, FAULT_S, RATE);
    int logged = modern.log().length();
    double usages = modern.metric(".usage", "COUNT"), used = modern.metric(".usage", "TOTAL_TIME");
    double timeouts = modern.metric(".timeout", "COUNT"),
        created = modern.metric(".creation", "COUNT");
    double begin = now();
    var undo = inject(modern, mysql, fault);
    System.out.println("   seconds   ok  failed  slowest ms   active  idle  pending");
    var evidence = new ArrayList<String>();
    for (int s = 0; s < FAULT_S; s++) {
      long wait = (long) (begin + (s + 1) * 1000 - now());
      if (wait > 0) Thread.sleep(wait);
      print(modern, begin + s * 1000, s);
      if (s == 3) {
        evidence.addAll(processlist(mysql));
        evidence.add("threads: " + modern.threads());
      }
    }
    evidence.add(
        "since it began: usage n=%.0f, mean %.0f ms; timeouts %.0f; connections created %.0f"
            .formatted(
                modern.metric(".usage", "COUNT") - usages,
                1000
                    * (modern.metric(".usage", "TOTAL_TIME") - used)
                    / Math.max(1, modern.metric(".usage", "COUNT") - usages),
                modern.metric(".timeout", "COUNT") - timeouts,
                modern.metric(".creation", "COUNT") - created));
    rate = 0;
    int waited = drain(modern, ".pending");
    Thread.sleep(2000); // the last ones that got a connection finish, if they can
    evidence.add(
        "traffic stopped, nobody waits any more after %d s, 2 s later active %.0f"
            .formatted(waited, modern.metric(".active", "VALUE")));
    evidence.add("   " + processlist(mysql).getFirst());
    evidence.forEach(e -> System.out.println("   " + e));
    var counted = new TreeMap<String, Integer>();
    var log = modern.log().substring(logged);
    for (var m = EXCEPTION.matcher(log); m.find(); )
      counted.merge(
          m.group(1)
              + (m.group(2) == null
                  ? ""
                  : m.group(2)
                      .replaceAll("after \\d+ms", "after N ms")
                      .replaceAll("waiting=\\d+", "waiting=N")
                      .replaceAll("(.{130}).+", "$1...")),
          1,
          Integer::sum);
    counted.entrySet().stream()
        .sorted((a, b) -> b.getValue() - a.getValue())
        .limit(8)
        .forEach(e -> System.out.printf("   log %4d x %s%n", e.getValue(), e.getKey()));
    for (var text : List.of("leak detection triggered", "(unleaked)"))
      System.out.printf(
          "   log %4d x \"%s\"%n", log.split(Pattern.quote(text), -1).length - 1, text);
    undo.close();
    modern.get("/extra/mode/0", 10);
    drain(modern, ".pending");
    drain(modern, ".active");
    Thread.sleep(500);
    rate = RATE;
    begin = now();
    Thread.sleep(2000);
    System.out.println("   the cause is gone:");
    print(modern, begin + 1000, 1);
  }

  /** Waits until this metric is 0, at most 60 s. Returns the seconds. */
  static int drain(Modern modern, String metric) throws Exception {
    double begin = now();
    while (modern.metric(metric, "VALUE") > 0 && now() - begin < 60_000) Thread.sleep(100);
    return (int) Math.round((now() - begin) / 1000);
  }

  static List<String> processlist(int mysql) {
    try {
      return Mysql.processlist(mysql, "quotes_modern");
    } catch (Exception e) {
      return List.of("processlist: " + e.getMessage().replaceAll("\\s+", " "));
    }
  }

  static AutoCloseable inject(Modern modern, int mysql, String fault) throws Exception {
    switch (fault) {
      case "leak" -> modern.get("/extra/mode/1", 5);
      case "hold" -> modern.get("/extra/mode/2", 5);
      case "slow" -> {
        Mysql.sql(mysql, "alter table quotes_modern.quote_offer alter index idx_quote invisible");
        return () ->
            Mysql.sql(mysql, "alter table quotes_modern.quote_offer alter index idx_quote visible");
      }
      case "lock" -> {
        var c = Mysql.open(mysql);
        c.setAutoCommit(false);
        c.createStatement()
            .execute("update quotes_modern.quote_offer set baggage = '1kg' where id <= 100");
        return () -> {
          c.rollback();
          c.close();
        };
      }
      default -> {
        Mysql.docker("kill", Mysql.NAME);
        var start =
            Thread.ofVirtual()
                .start(() -> {
                  try {
                    Thread.sleep(2000);
                    Mysql.docker("start", Mysql.NAME);
                  } catch (Exception e) {
                    System.out.println(e);
                  }
                });
        return () -> {
          start.join();
          Mysql.ready(mysql);
        };
      }
    }
    return () -> {};
  }

  static void print(Modern modern, double from, int second) {
    var all = answers.stream().filter(a -> a.end >= from && a.end < from + 1000).toList();
    long ok = all.stream().filter(a -> a.answer.code() == 200).count();
    System.out.printf(
        "   %7d %4d %7d %11d %8.0f %5.0f %8.0f%n",
        second + 1,
        ok,
        all.size() - ok,
        all.stream().mapToLong(a -> a.answer.ms()).max().orElse(0),
        modern.metric(".active", "VALUE"),
        modern.metric(".idle", "VALUE"),
        modern.metric(".pending", "VALUE"));
  }

  static double now() {
    return System.nanoTime() / 1e6;
  }

  /** Four kinds of requests in turn, not waiting for the earlier ones. */
  static void load(Modern modern) {
    double next = now();
    for (int i = 0; ; i++) {
      while (rate == 0) {
        LockSupport.parkNanos(5_000_000);
        next = now();
      }
      var path =
          switch (i % 4) {
            case 0 -> "/quotes/" + (1 + i % 50);
            case 1 -> "/extra/edit/" + (1 + i % 100);
            case 2 -> "/extra/confirm?ms=5";
            default -> "/extra/report";
          };
      Thread.startVirtualThread(() -> {
        var a = modern.get(path, 5);
        answers.add(new Answer(now(), a));
      });
      next += 1000.0 / rate;
      long wait = (long) ((next - now()) * 1e6);
      if (wait > 0) LockSupport.parkNanos(wait);
    }
  }

  public static int grade(String seed, String guess) {
    var order = order(seed);
    var words = guess.trim().split("[,\\s]+");
    int right = 0;
    for (int i = 0; i < order.size(); i++) {
      var said = i < words.length ? words[i] : "nothing";
      if (said.equals(order.get(i))) right++;
      System.out.printf(
          "%c  you said %-8s it was %-8s %s%n",
          'A' + i, said, order.get(i), said.equals(order.get(i)) ? "right" : "WRONG");
    }
    System.out.println(right + " of " + order.size());
    return right == order.size() ? 0 : 1;
  }
}
