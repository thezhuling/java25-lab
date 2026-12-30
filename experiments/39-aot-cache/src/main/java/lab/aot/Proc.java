package lab.aot;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** A child process. Its output is read line by line as it comes, so waiting costs no polling. */
class Proc implements AutoCloseable {
  private static final Set<Process> all = ConcurrentHashMap.newKeySet();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly)));
  }

  final Process process;
  final long started;
  final List<String> output = new ArrayList<>();
  private final BufferedReader reader;
  private Thread drain;

  Proc(Path directory, Map<String, String> environment, List<String> command) throws Exception {
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    if (directory != null) builder.directory(directory.toFile());
    // options from outside would make training and use differ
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

  Proc(Path directory, List<String> command) throws Exception {
    this(directory, Map.of(), command);
  }

  /** Returns the rest of the line that starts with the prefix, or null if the process ended. */
  String await(String prefix) throws Exception {
    for (String line; (line = reader.readLine()) != null; ) {
      output.add(line);
      if (line.startsWith(prefix)) {
        drain();
        return line.substring(prefix.length()).strip();
      }
    }
    return null;
  }

  /** Collects the rest of the output in the background. */
  void drain() {
    if (drain != null) return;
    drain =
        Thread.startVirtualThread(() -> {
          try {
            for (String line; (line = reader.readLine()) != null; )
              synchronized (output) {
                output.add(line);
              }
          } catch (IOException e) {
            /* the process is gone */
          }
        });
  }

  int port() throws Exception {
    var port = await("READY");
    if (port == null)
      throw new IllegalStateException("did not start:\n" + String.join("\n", output));
    return Integer.parseInt(port);
  }

  /** Waits for the normal end. Never kills on its own: a killed training run writes no cache. */
  int end() throws Exception {
    if (drain == null) await("\0"); // no such line, so it reads to the end
    if (!process.waitFor(3, TimeUnit.MINUTES))
      throw new IllegalStateException("still running:\n" + String.join("\n", output));
    if (drain != null) drain.join(10_000); // a grandchild may still hold the pipe
    all.remove(process);
    return process.exitValue();
  }

  /** SIGTERM, then wait. Process.destroy() would also close the output we still want to read. */
  int stop() throws Exception {
    process.toHandle().destroy();
    return end();
  }

  @Override
  public void close() throws Exception {
    process.descendants().forEach(ProcessHandle::destroyForcibly); // a script may have children
    if (process.isAlive()) process.destroyForcibly().waitFor();
    all.remove(process);
  }
}
