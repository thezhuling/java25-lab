package lab.ecosystem;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** A JVM with the classpath of one module and a home directory of its own. */
class Child implements AutoCloseable {
  /** Whoever starts a process puts it here with start(...). */
  static final Set<Process> ALL = ConcurrentHashMap.newKeySet();

  private static boolean closed;
  private static final AtomicInteger COUNT = new AtomicInteger();

  final Path home;
  private final String name;
  final Process process;
  final List<String> log = java.util.Collections.synchronizedList(new ArrayList<>());
  private final PrintStream in;
  private final LinkedBlockingQueue<String> answers = new LinkedBlockingQueue<>();
  private final Thread reader;

  /** What differs from child to child; everything else is the same for all. */
  record Setup(
      String module, String mainClass, Map<String, String> env, List<String> jvm, Path home) {
    Setup(String module, String mainClass, Map<String, String> env) {
      this(module, mainClass, env, List.of(), null);
    }

    Setup jvm(String... options) {
      return new Setup(module, mainClass, env, List.of(options), home);
    }

    Setup home(Path home) {
      return new Setup(module, mainClass, env, jvm, home);
    }
  }

  Child(Setup setup, String... arguments) throws IOException {
    // Nacos keeps snapshots under user.home, Sentinel and XXL-Job log there: nothing of that may
    // reach the real one, and an old snapshot would answer for a server that is down
    name = "%02d-%s".formatted(COUNT.incrementAndGet(), setup.module);
    home = setup.home != null ? setup.home : Main.temp("home");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Xmx256m",
                "-Duser.home=" + home,
                "-Djava.io.tmpdir=" + home,
                "-Dstdout.encoding=UTF-8",
                "-Duser.timezone=Asia/Shanghai",
                "-Dspring.main.banner-mode=off",
                "-Dlab.processors=" + Main.TARGET.resolve(setup.module + "/processors")));
    command.addAll(setup.jvm);
    command.addAll(List.of("-cp", classpath(setup.module), "lab.ecosystem." + setup.mainClass));
    command.addAll(List.of(arguments));
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().putAll(setup.env);
    process = start(builder);
    in = new PrintStream(process.getOutputStream(), true);
    reader = Thread.ofVirtual().start(() -> read(process.inputReader()));
  }

  /** Nothing starts any more once the shutdown hook has begun to clean up. */
  static Process start(ProcessBuilder builder) throws IOException {
    synchronized (ALL) {
      if (closed) throw new IllegalStateException("shutting down");
      var process = builder.start();
      ALL.add(process);
      return process;
    }
  }

  static void closeAll() {
    synchronized (ALL) {
      closed = true;
      for (var p : ALL) p.destroyForcibly().onExit().join();
    }
  }

  static String classpath(String module) {
    var tree = Main.TARGET.resolve(module);
    return tree.resolve("classes") + File.pathSeparator + tree.resolve("lib") + "/*";
  }

  private void read(BufferedReader out) {
    // target/logs keeps everything a child printed, for looking into a surprise
    try (var copy = new PrintStream(Main.logFile(name).toFile())) {
      for (String line; (line = out.readLine()) != null; ) {
        copy.println(line);
        if (line.startsWith("R ")) answers.add(line.substring(2));
        else log.add(line);
      }
    } catch (IOException e) {
      log.add(e.toString());
    }
    answers.add("ENDED");
  }

  /** The next answer; the first one says whether the application started. */
  String answer(int seconds) throws InterruptedException {
    var answer = answers.poll(seconds, TimeUnit.SECONDS);
    if (answer == null) throw new IllegalStateException("no answer after " + seconds + " s");
    if (answer.equals("ENDED")) throw new IllegalStateException("child has ended\n" + tail());
    return answer;
  }

  Child ready() throws InterruptedException {
    var answer = answer(60);
    if (!answer.startsWith("READY")) throw new IllegalStateException(answer + "\n" + tail());
    return this;
  }

  String ask(String command) throws InterruptedException {
    in.println(command);
    return answer(60);
  }

  /** For a child that only prints its checks and ends. */
  int finish(int seconds) throws InterruptedException {
    if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      log.add("not finished after " + seconds + " s");
    }
    reader.join();
    ALL.remove(process);
    return process.waitFor();
  }

  /** The first line with the text, or null. */
  String line(String text) {
    synchronized (log) {
      return log.stream().filter(l -> l.contains(text)).findFirst().orElse(null);
    }
  }

  String tail() {
    synchronized (log) {
      return String.join("\n", log.subList(Math.max(0, log.size() - 15), log.size()));
    }
  }

  void kill() throws InterruptedException {
    process.destroyForcibly().waitFor();
    ALL.remove(process);
  }

  /** End of input: the child closes its context in order. */
  @Override
  public void close() throws InterruptedException {
    in.close();
    if (!process.waitFor(20, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
    ALL.remove(process);
  }
}
