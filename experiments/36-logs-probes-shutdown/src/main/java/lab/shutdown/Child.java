package lab.shutdown;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;

/** A service in a JVM of its own. stop() is a SIGTERM, what a deploy script or Kubernetes sends. */
class Child implements AutoCloseable {
  static final Set<Process> all = ConcurrentHashMap.newKeySet();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly)));
  }

  record Line(long at, String text) {}

  static final int FIRST_PORT = 8080;

  private final String machine; // null: this computer
  private final List<String> command;
  Process process;
  final int port; // as seen from this computer
  final List<Line> out = new CopyOnWriteArrayList<>(), err = new CopyOnWriteArrayList<>();
  private final List<Thread> readers = new ArrayList<>();

  /** This jar as a service on this computer. */
  static Child app(int port, String... args) throws IOException {
    return new Child(jar(), port, JVM, appArgs(args));
  }

  static Path jar() {
    return Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  }

  static final List<String> JVM = List.of("-Xmx64m", "-XX:TieredStopAtLevel=1");

  static List<String> appArgs(String... args) {
    var all = new ArrayList<>(List.of("app", "--spring.threads.virtual.enabled=true"));
    if (List.of(args).stream().noneMatch(a -> a.contains("datasource.url")))
      all.add(
          "--spring.autoconfigure.exclude="
              + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration");
    all.addAll(List.of(args));
    return all;
  }

  Child(Path jar, int port, List<String> jvm, List<String> args) throws IOException {
    this(null, port, command(Path.of(System.getProperty("java.home"), "bin/java"), jar, jvm, args));
    command.addAll(List.of("--server.port=" + port, "--server.address=127.0.0.1"));
    start();
  }

  /** In a machine of the cluster. The shell tells its pid and then becomes the JVM. */
  Child(Cluster cluster, String machine, int inside, List<String> jvm, List<String> args)
      throws IOException {
    this(
        machine,
        cluster.published(machine, inside),
        List.of("docker", "exec", machine, "sh", "-c", "echo $$; exec \"$@\"", "sh"));
    command.addAll(command(Path.of("java"), Path.of("/app.jar"), jvm, args));
    command.add("--server.port=" + inside);
    start();
  }

  private Child(String machine, int port, List<String> command) {
    this.machine = machine;
    this.port = port;
    this.command = new ArrayList<>(command);
  }

  private static List<String> command(Path java, Path jar, List<String> jvm, List<String> args) {
    var command = new ArrayList<>(List.of(java.toString()));
    command.addAll(jvm);
    command.addAll(List.of("-jar", jar.toString()));
    command.addAll(args);
    return command;
  }

  /** Any other program that ends with us. */
  static void start(String... command) throws IOException {
    all.add(
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start());
  }

  private void start() throws IOException {
    process = new ProcessBuilder(command).start();
    all.add(process);
    read(process.inputReader(), out);
    read(process.errorReader(), err);
  }

  private void read(BufferedReader from, List<Line> to) {
    readers.add(
        Thread.ofVirtual()
            .start(() -> {
              try (from) {
                for (String s; (s = from.readLine()) != null; )
                  to.add(new Line(System.nanoTime(), s));
              } catch (IOException e) {
                /* killed */
              }
            }));
  }

  /** Waits for the readiness probe, not for the open port. */
  Child ready() throws InterruptedException {
    return ready(port);
  }

  Child ready(int probePort) throws InterruptedException {
    long end = System.nanoTime() + 60_000_000_000L;
    while (Http.get(probePort, "/actuator/health/readiness").status() != 200) {
      if (!process.isAlive() || System.nanoTime() > end)
        throw new IllegalStateException("did not start\n" + tail());
      Thread.sleep(20);
    }
    return this;
  }

  String tail() {
    var texts = new ArrayList<String>();
    out.forEach(l -> texts.add(l.text));
    err.forEach(l -> texts.add(l.text));
    return String.join("\n", texts.subList(Math.max(0, texts.size() - 25), texts.size()));
  }

  /** How long it took to exit, in ms. */
  long stop() throws InterruptedException {
    long t = System.nanoTime();
    // not process.destroy(), that would also stop us from reading what it still says
    if (machine == null) process.toHandle().destroy();
    else Cluster.docker("exec", machine, "sh", "-c", "kill -TERM " + out.getFirst().text);
    process.waitFor();
    long ms = (System.nanoTime() - t) / 1_000_000;
    close();
    return ms;
  }

  @Override
  public void close() throws InterruptedException {
    if (machine != null && process.isAlive() && !out.isEmpty())
      Cluster.docker("exec", machine, "sh", "-c", "kill -KILL " + out.getFirst().text);
    process.destroyForcibly().waitFor();
    for (var r : readers) r.join();
    all.remove(process);
  }

  /** Below the range the system takes for outgoing connections, so nobody grabs it in between. */
  static int freePort() {
    while (true) {
      int port = ThreadLocalRandom.current().nextInt(20_000, 40_000);
      try (var _ = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
        return port;
      } catch (IOException e) {
        /* taken */
      }
    }
  }
}
