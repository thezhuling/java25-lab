package lab.webflux;

import java.io.File;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A child JVM of this jar. */
class Proc implements AutoCloseable {
  record Event(long at, String text) {}

  record Reply(int status, String body, long ms) {}

  static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  final List<Event> events = new CopyOnWriteArrayList<>();
  final List<String> log = new CopyOnWriteArrayList<>();
  int port;
  String server = "";

  private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
  private final Process process;
  private final PrintStream commands;
  private final Thread reader;

  /** JVM options, main class or -jar, then arguments. */
  Proc(List<String> arguments) throws Exception {
    var command =
        new ArrayList<>(
            List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
    command.add("--enable-native-access=ALL-UNNAMED");
    command.addAll(arguments);
    process = new ProcessBuilder(command).redirectErrorStream(true).start();
    Runtime.getRuntime().addShutdownHook(new Thread(process::destroyForcibly));
    commands = new PrintStream(process.getOutputStream(), true);
    reader = Thread.startVirtualThread(this::read);
  }

  static String classPath() {
    // the manifest of this jar names the libraries
    return new File(System.getProperty("java.class.path")).getAbsolutePath();
  }

  /** The service, ready to take requests. Options starting with -- are Spring properties. */
  static Proc app(int upstream, String... options) throws Exception {
    var arguments = new ArrayList<String>();
    for (var o : options) if (!o.startsWith("--")) arguments.add(o);
    arguments.addAll(List.of("-Dlab.upstream=" + upstream, "-cp", classPath()));
    arguments.addAll(List.of("lab.webflux.Main", "child"));
    for (var o : options) if (o.startsWith("--")) arguments.add(o);
    var proc = new Proc(arguments);
    var ready = proc.answer().split(" ");
    proc.port = Integer.parseInt(ready[0]);
    proc.server = ready[1];
    proc.get("/ping"); // the first request loads classes
    return proc;
  }

  private void read() {
    try (var lines = process.inputReader()) {
      for (String line; (line = lines.readLine()) != null; ) {
        if (line.startsWith("R ")) answers.add(line.substring(2));
        else if (line.startsWith("E ")) {
          var parts = line.split(" ", 3);
          events.add(new Event(Long.parseLong(parts[1]), parts[2]));
        } else log.add(line);
      }
    } catch (Exception e) {
      log.add(e.toString());
    }
  }

  String answer() throws InterruptedException {
    for (int i = 0; i < 600; i++) {
      var answer = answers.poll(100, TimeUnit.MILLISECONDS);
      if (answer != null) return answer;
      if (!process.isAlive() && answers.isEmpty()) break;
    }
    throw new IllegalStateException("no answer from the child:\n" + String.join("\n", log));
  }

  String ask(String command) throws InterruptedException {
    commands.println(command);
    return answer();
  }

  /** Everything a program without a service prints. */
  List<String> output() throws InterruptedException {
    process.waitFor();
    reader.join();
    return log;
  }

  Reply get(String path) throws Exception {
    long t = System.nanoTime();
    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
    var r = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    return new Reply(r.statusCode(), r.body(), (System.nanoTime() - t) / 1_000_000);
  }

  /** Waits for the first event with this text at the start, null if it does not come. */
  Event event(String start, long timeoutMs) throws InterruptedException {
    long end = System.currentTimeMillis() + timeoutMs;
    while (true) {
      for (var e : events) if (e.text.startsWith(start)) return e;
      if (System.currentTimeMillis() > end) return null;
      Thread.sleep(5);
    }
  }

  @Override
  public void close() throws InterruptedException {
    process.destroy();
    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
  }
}
