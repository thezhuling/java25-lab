package lab.image;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** A child process. Its output is read line by line as it comes, so waiting costs no polling. */
class Proc implements AutoCloseable {
  static final Set<Process> all = ConcurrentHashMap.newKeySet();

  final Process process;
  final long started;
  final List<String> output = new ArrayList<>();
  private final BufferedReader reader;
  private Thread drain;

  Proc(Path directory, Map<String, String> environment, List<String> command) throws Exception {
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    if (directory != null) builder.directory(directory.toFile());
    builder
        .environment()
        .keySet()
        .removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_AOT_VM_OPTIONS"));
    builder.environment().putAll(environment);
    started = System.nanoTime();
    process = builder.start();
    all.add(process);
    reader = process.inputReader();
  }

  Proc(List<String> command) throws Exception {
    this(null, Map.of(), command);
  }

  /** Returns the rest of the line that starts with the prefix, or null if the process ended. */
  String await(String prefix) throws Exception {
    for (String line; (line = reader.readLine()) != null; ) {
      add(line);
      if (line.startsWith(prefix)) return line.substring(prefix.length()).strip();
    }
    return null;
  }

  /** Writes a line and waits for the answer. Not possible after drain(). */
  String ask(String line, String prefix) throws Exception {
    var out = new PrintStream(process.getOutputStream(), true);
    out.println(line);
    return await(prefix);
  }

  /** Collects the rest of the output in the background. */
  void drain() {
    if (drain != null) return;
    drain =
        Thread.startVirtualThread(() -> {
          try {
            for (String line; (line = reader.readLine()) != null; ) add(line);
          } catch (IOException e) {
            /* the process is gone */
          }
        });
  }

  private void add(String line) {
    synchronized (output) {
      output.add(line);
    }
  }

  List<String> lines() {
    synchronized (output) {
      return List.copyOf(output);
    }
  }

  String tail() {
    var lines = lines();
    return "\n        "
        + String.join("\n        ", lines.subList(Math.max(0, lines.size() - 12), lines.size()));
  }

  boolean ended(long seconds) throws Exception {
    drain();
    if (!process.waitFor(seconds, TimeUnit.SECONDS)) return false;
    drain.join(10_000);
    all.remove(process);
    return true;
  }

  int end() throws Exception {
    if (!ended(300)) throw new IllegalStateException("still running:" + tail());
    return process.exitValue();
  }

  /** Politely, because a script may have a trap that removes its own containers and images. */
  static void terminate(Process p) {
    try {
      // Ctrl-C reached it as well, and another signal would break off its trap
      if (p.waitFor(5, TimeUnit.SECONDS)) return;
      p.descendants().forEach(ProcessHandle::destroy);
      p.toHandle().destroy();
      if (!p.waitFor(8, TimeUnit.SECONDS)) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly().waitFor();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() throws Exception {
    process.descendants().forEach(ProcessHandle::destroyForcibly);
    if (process.isAlive()) process.destroyForcibly().waitFor();
    all.remove(process);
  }
}
