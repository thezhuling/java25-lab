package lab.ecosystem;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Containers of this lesson only: every name starts with lesson42-, every port is on 127.0.0.1. */
class Docker {
  private static final String PREFIX = "lesson42-";
  private static final Set<String> started = new LinkedHashSet<>();
  private static boolean closed;

  /** The exit code is checked; the environment carries secrets, so they are on no command line. */
  static synchronized void run(
      String name,
      String memory,
      Map<Integer, Integer> ports,
      Map<String, String> env,
      String... rest)
      throws Exception {
    if (closed) throw new IllegalStateException("shutting down");
    remove(name); // left over from a killed run
    var command =
        new ArrayList<>(
            List.of("docker", "run", "-d", "--name", PREFIX + name, "--memory", memory));
    ports.forEach(
        (host, container) -> command.addAll(List.of("-p", "127.0.0.1:" + host + ":" + container)));
    env.keySet().forEach(key -> command.addAll(List.of("-e", key)));
    command.addAll(List.of(rest));
    started.add(name);
    var result = execute(env, command);
    if (result.exit != 0)
      throw new IllegalStateException("docker run " + name + ": " + result.out.strip());
  }

  static void stop(String name) throws Exception {
    check("docker", "stop", "-t", "5", PREFIX + name);
  }

  static void start(String name) throws Exception {
    check("docker", "start", PREFIX + name);
  }

  static boolean exec(String name, String... command) throws Exception {
    var all = new ArrayList<>(List.of("docker", "exec", PREFIX + name));
    all.addAll(List.of(command));
    return execute(Map.of(), all).exit == 0;
  }

  /** Waits for the check inside the container, and says why when the container is gone. */
  static double waitUntil(String name, int seconds, String... check) throws Exception {
    var start = System.nanoTime();
    while (!exec(name, check)) {
      var state =
          execute(
              Map.of(),
              List.of(
                  "docker",
                  "inspect",
                  "-f",
                  "{{.State.Status}} exit code {{.State.ExitCode}}",
                  PREFIX + name));
      if (!state.out.startsWith("running"))
        throw new IllegalStateException("container " + name + ": " + state.out.strip());
      if (Main.since(start) > seconds)
        throw new IllegalStateException(name + " not ready after " + seconds + " s\n" + logs(name));
      Thread.sleep(500);
    }
    return Main.since(start);
  }

  static String logs(String name) throws Exception {
    return logs(name, 30);
  }

  static String logs(String name, int lines) throws Exception {
    return execute(Map.of(), List.of("docker", "logs", "--tail", "" + lines, PREFIX + name)).out;
  }

  static synchronized void remove(String name) throws Exception {
    execute(Map.of(), List.of("docker", "rm", "-f", "-v", PREFIX + name));
    started.remove(name);
  }

  /** From the shutdown hook. Synchronized, so a docker run in progress has ended before. */
  static synchronized void close() {
    closed = true;
    for (var name : List.copyOf(started))
      try {
        remove(name);
      } catch (Exception e) {
        System.err.println("could not remove " + PREFIX + name + ": " + e.getMessage());
      }
  }

  /** The first free pair of ports p and p + 1000: the Nacos client derives the second itself. */
  static int freePair() {
    for (int p = 28848; p < 29800; p++) if (free(p) && free(p + 1000)) return p;
    throw new IllegalStateException("no free pair of ports");
  }

  static int freePort() throws IOException {
    try (var s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  private static boolean free(int port) {
    // both: something may listen on every address, or only on this one
    try (var a = new ServerSocket(port);
        var b = new ServerSocket()) {
      a.close();
      b.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port));
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  private static void check(String... command) throws Exception {
    var result = execute(Map.of(), List.of(command));
    if (result.exit != 0) throw new IllegalStateException(result.out.strip());
  }

  private record Result(int exit, String out) {}

  private static Result execute(Map<String, String> env, List<String> command) throws Exception {
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().putAll(env);
    var process = builder.start();
    var out = new String(process.getInputStream().readAllBytes());
    if (!process.waitFor(2, TimeUnit.MINUTES)) process.destroyForcibly();
    return new Result(process.waitFor(), out);
  }
}
