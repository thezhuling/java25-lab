package lab.image;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A running container of one of the images. */
class Box implements AutoCloseable {
  final String name;
  final Proc p;

  /** Options of docker run come first, the image follows, then what goes to the entrypoint. */
  Box(String label, String image, List<String> options, String... args) throws Exception {
    name = Docker.container(label);
    var command = new ArrayList<>(List.of("run", "--name", name));
    command.addAll(options);
    command.add(image);
    command.addAll(List.of(args));
    p = new Proc(Docker.command(command));
  }

  /** Starts a container that was only created so far. */
  Box(String created) throws Exception {
    name = created;
    p = new Proc(Docker.command(List.of("start", "-a", created)));
  }

  static List<String> limits(String cpus, String memory, String... more) {
    var all = new ArrayList<>(List.of("--cpus", cpus, "--memory", memory));
    all.addAll(List.of("--memory-swap", memory)); // no swap, so the limit is the limit
    all.addAll(List.of(more));
    return all;
  }

  /** Waits for READY and returns the rest of the line: the time in the container, the version. */
  String[] ready() throws Exception {
    var line = p.await("READY");
    if (line == null) throw new IllegalStateException(name + " did not start:" + p.tail());
    p.drain();
    return line.split(" ");
  }

  String exec(String... command) throws Exception {
    var all = new ArrayList<>(List.of("exec", name));
    all.addAll(List.of(command));
    return Docker.run(all.toArray(String[]::new));
  }

  int port() throws Exception {
    return Integer.parseInt(Docker.run("port", name, "8080/tcp").replaceFirst(".*:", ""));
  }

  record Stopped(double seconds, int exit) {}

  Stopped stop(int grace) throws Exception {
    long start = System.nanoTime();
    Docker.run("stop", "-t", "" + grace, name);
    double seconds = (System.nanoTime() - start) / 1e9;
    p.ended(10);
    return new Stopped(seconds, Integer.parseInt(Docker.inspect(name, ".State.ExitCode")));
  }

  @Override
  public void close() throws Exception {
    Docker.run("rm", "-f", "-v", name);
    p.close();
    Docker.containers.remove(name);
  }

  // ---- where the classes come from

  static final String CLASS_LOG = "/tmp/classes.log";

  record Sources(int appCached, int appOther, int jdkCached, int jdkOther) {
    @Override
    public String toString() {
      return "libraries and application %d of %d from the cache, JDK %d of %d"
          .formatted(appCached, appCached + appOther, jdkCached, jdkCached + jdkOther);
    }
  }

  private static final Pattern JDK = Pattern.compile("(java|javax|jdk|sun|com\\.sun)\\..*");

  /** Reads the class+load log. Classes made at run time, such as lambdas, count as not cached. */
  Sources sources() throws Exception {
    int[] n = new int[4];
    for (var line : exec("cat", CLASS_LOG).split("\n")) {
      int at = line.indexOf(" source: ");
      if (at < 0) continue;
      boolean jdk = JDK.matcher(line.substring(line.lastIndexOf(' ', at - 1) + 1, at)).matches();
      n[(jdk ? 2 : 0) + (line.contains("shared objects file") ? 0 : 1)]++;
    }
    return new Sources(n[0], n[1], n[2], n[3]);
  }
}
