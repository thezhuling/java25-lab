package lab.bulk;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A child JVM: one command per line on stdin, one answer "R ..." per command on stdout. */
class Proc implements AutoCloseable {
  static final Set<Process> all = ConcurrentHashMap.newKeySet();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly)));
  }

  final String hello;
  private final Process process;
  private final BufferedReader out;
  private final PrintStream in;
  private final List<String> log = new ArrayList<>();

  Proc(List<String> arguments) throws Exception {
    var command =
        new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString()));
    command.addAll(arguments);
    process = new ProcessBuilder(command).redirectErrorStream(true).start();
    all.add(process);
    in = new PrintStream(process.getOutputStream(), true);
    out = process.inputReader();
    hello = answer();
  }

  String ask(String command) {
    in.println(command);
    return answer();
  }

  private String answer() {
    try {
      for (String line; (line = out.readLine()) != null; )
        if (line.startsWith("R ")) return line.substring(2);
        else log.add(line);
    } catch (IOException e) {
      log.add(e.toString());
    }
    throw new IllegalStateException("child has ended\n" + String.join("\n", log));
  }

  /** Ends the input and returns the last answer. */
  String finish() throws InterruptedException {
    in.close();
    String last = answer();
    process.waitFor();
    all.remove(process);
    return last;
  }

  @Override
  public void close() throws InterruptedException {
    in.close();
    process.waitFor();
    all.remove(process);
  }
}
