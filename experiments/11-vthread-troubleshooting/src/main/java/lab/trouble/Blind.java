package lab.trouble;

import java.time.Duration;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * STOP. This is the exercise of lesson 11. Reading on spoils it: start it, and find out from
 * outside what is wrong.
 */
class Blind {
  static final Duration LIMIT = Duration.ofMinutes(20); // it blocks measurements while it runs
  static final AtomicLong accepted = new AtomicLong(), finished = new AtomicLong();
  static final Set<Long> proof = ConcurrentHashMap.newKeySet();
  static final Map<Long, Long> since = new ConcurrentHashMap<>();
  static String kind, method;

  static final class Account {}

  static final Account[] accounts = {new Account(), new Account(), new Account(), new Account()};
  static final Semaphore desk = new Semaphore(8);

  static void run(String name) throws Exception {
    ExecutorService work =
        Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("task-", 1).factory());
    switch (name) {
      case "A" -> {
        kind = "saturation";
        method = "remote";
        every(100, work, i -> visit());
      }
      case "B" -> {
        kind = "deadlock";
        method = "move";
        every(100, work, Blind::transfer);
      }
      case "C" -> {
        kind = "leak";
        method = "reply";
        every(100, work, Blind::request);
      }
      default -> {
        System.out.println("LAB_FAULT must be A, B or C");
        return;
      }
    }
    System.out.printf(
        """
        Service %s is running, pid %d. Users say it is slow or hangs. Use another terminal and the tools of JDK 25.
        It stops by itself after %d minutes. Do not start bin/lesson for this lesson meanwhile, it would rebuild the jar.
        When you know what is wrong, type one line here:
            <deadlock|leak|saturation> <method> <thread id>
        method: where the threads that cause it are standing, not the ones that only wait behind them; name only, no class
        thread id: the number of one thread that proves it
        Type status for the counters, quit to stop.
        """,
        name, ProcessHandle.current().pid(), LIMIT.toMinutes());
    Thread.ofPlatform()
        .daemon()
        .name("time-limit")
        .start(() -> {
          pause(LIMIT.toMillis());
          System.out.println("time is up");
          System.exit(0);
        });
    var in = new Scanner(System.in);
    while (in.hasNextLine()) {
      var line = in.nextLine().strip();
      if (line.equals("quit")) break;
      if (line.isEmpty()) continue;
      if (line.equals("status")) {
        System.out.printf("accepted %d, finished %d%n", accepted.get(), finished.get());
        continue;
      }
      if (check(line.split("\\s+"))) break;
    }
    System.exit(0);
  }

  static boolean check(String[] answer) {
    if (answer.length != 3) {
      System.out.println("three words, please");
      return false;
    }
    if (!answer[0].equalsIgnoreCase(kind)) {
      System.out.println("no: the evidence does not fit that kind of fault");
      return false;
    }
    boolean where = answer[1].replaceAll(".*\\.|\\(.*", "").equals(method);
    long tid = answer[2].matches("#?\\d{1,18}") ? Long.parseLong(answer[2].replace("#", "")) : -1;
    boolean who =
        kind.equals("leak")
            ? System.nanoTime() - since.getOrDefault(tid, Long.MAX_VALUE) > 5_000_000_000L
                && since.containsKey(tid)
            : proof.contains(tid);
    System.out.println(
        "kind: yes   method: " + (where ? "yes" : "no") + "   thread: " + (who ? "yes" : "no"));
    if (where && who) System.out.println("Solved. Write down which command showed it.");
    return where && who;
  }

  interface Task {
    void run(int i) throws Exception;
  }

  static void every(int ms, ExecutorService work, Task task) {
    Thread.ofPlatform()
        .daemon()
        .name("clock")
        .start(() -> {
          for (int i = 0; ; i++) {
            int n = i;
            accepted.incrementAndGet();
            work.execute(() -> {
              try {
                task.run(n);
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
              finished.incrementAndGet();
            });
            pause(ms);
          }
        });
  }

  static void visit() {
    desk.acquireUninterruptibly();
    try {
      remote();
    } finally {
      desk.release();
    }
  }

  static void remote() {
    proof.add(Thread.currentThread().threadId());
    pause(1000);
  }

  static void transfer(int i) {
    if (i == 20) meet(0, 1);
    else if (i == 21) meet(1, 0);
    else move(accounts[Math.min(i % 4, 2)], accounts[3], 0);
  }

  static void meet(int from, int to) {
    proof.add(Thread.currentThread().threadId());
    move(accounts[from], accounts[to], 500);
  }

  static void move(Account from, Account to, long ms) {
    synchronized (from) {
      pause(ms);
      synchronized (to) {
        pause(5);
      }
    }
  }

  static void request(int i) {
    var answer = new CompletableFuture<String>();
    if (i % 5 != 0)
      answer.completeOnTimeout(
          "ok", ThreadLocalRandom.current().nextInt(50, 1500), TimeUnit.MILLISECONDS);
    long me = Thread.currentThread().threadId();
    since.put(me, System.nanoTime());
    reply(answer);
    since.remove(me);
  }

  static void reply(CompletableFuture<String> answer) {
    answer.join();
  }

  static void pause(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
