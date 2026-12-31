package lab.nativeimage;

import java.io.BufferedReader;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Child processes. */
class Sh {
  record Result(int exit, String output) {
    String orFail(String what) {
      if (exit != 0) throw new IllegalStateException(what + " exited with " + exit + "\n" + output);
      return output.strip();
    }
  }

  static Result run(Map<String, String> environment, Path directory, List<String> command)
      throws Exception {
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    if (directory != null) builder.directory(directory.toFile());
    builder.environment().putAll(environment);
    var p = builder.start();
    p.getOutputStream().close();
    var output = new String(p.getInputStream().readAllBytes());
    return new Result(p.waitFor(), output);
  }

  static Result docker(String... args) throws Exception {
    var command = new ArrayList<>(List.of("docker"));
    command.addAll(List.of(args));
    return run(Map.of(), null, command);
  }

  /** Runs docker, fails if it fails, and returns what it printed. */
  static String must(String... args) throws Exception {
    return docker(args).orFail("docker " + String.join(" ", args));
  }

  /** A process that is asked one line at a time. */
  static class Dialog implements AutoCloseable {
    private final Process process;
    private final BufferedReader in;
    private final PrintStream out;

    Dialog(String... command) throws Exception {
      process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
      in = process.inputReader();
      out = new PrintStream(process.getOutputStream(), true);
    }

    void say(String line) {
      out.println(line);
    }

    /** The rest of the next line that starts with the prefix. */
    String await(String prefix) throws Exception {
      for (String line; (line = in.readLine()) != null; ) {
        if (line.startsWith("ERROR")) throw new IllegalStateException(line);
        if (line.startsWith(prefix)) return line.substring(prefix.length()).strip();
      }
      throw new IllegalStateException("the process ended before " + prefix);
    }

    @Override
    public void close() {
      process.destroy();
    }
  }
}
