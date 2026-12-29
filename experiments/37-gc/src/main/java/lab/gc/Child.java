package lab.gc;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** One JVM running a class of lab.gc.child. Its answers are the stdout lines "R key=value ...". */
class Child implements AutoCloseable {
  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  private static final Set<Process> ALL = ConcurrentHashMap.newKeySet();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> ALL.forEach(Process::destroyForcibly)));
  }

  final Process process;
  final List<String> log = new CopyOnWriteArrayList<>();
  private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();

  Child(Path jdk, List<String> flags, String main, Object... args) throws Exception {
    var command = new ArrayList<String>();
    command.add(jdk.resolve("bin/java").toString());
    command.addAll(flags);
    command.addAll(List.of("-cp", JAR.toString(), "lab.gc.child." + main));
    for (var a : args) command.add("" + a);
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"));
    process = builder.start();
    ALL.add(process);
    var reader =
        new Thread(() -> {
          try (var out = process.inputReader()) {
            for (String line; (line = out.readLine()) != null; )
              if (line.startsWith("R ")) answers.add(line.substring(2));
              else log.add(line);
          } catch (java.io.IOException e) {
            // killed
          }
        });
    reader.setDaemon(true);
    reader.start();
  }

  /** Null if the JVM ended or the time is over without an answer. */
  String line(double seconds) throws InterruptedException {
    long end = System.nanoTime() + (long) (seconds * 1e9);
    while (System.nanoTime() < end) {
      var line = answers.poll(100, TimeUnit.MILLISECONDS);
      if (line != null) return line;
      if (!process.isAlive()) return answers.poll(200, TimeUnit.MILLISECONDS);
    }
    return null;
  }

  Map<String, String> answer(double seconds) throws InterruptedException {
    var line = line(seconds);
    if (line == null) return null;
    var map = new HashMap<String, String>();
    for (var pair : line.split(" "))
      map.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
    return map;
  }

  void next() throws Exception {
    process.getOutputStream().write('\n');
    process.getOutputStream().flush();
  }

  @Override
  public void close() throws InterruptedException {
    process.destroyForcibly().waitFor();
    ALL.remove(process);
  }
}
