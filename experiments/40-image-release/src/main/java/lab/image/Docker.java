package lab.image;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/// The docker command line, and a record of everything made with it. Names are written down before
/// they are used, and removed at the end, after an exception and after Ctrl-C. Nothing else is ever
/// touched, and nothing is pruned.
class Docker {
  static final String PREFIX =
      "lesson40-%06x".formatted(ThreadLocalRandom.current().nextInt(1 << 24));
  static final Set<String> containers = ConcurrentHashMap.newKeySet(),
      images = ConcurrentHashMap.newKeySet(),
      networks = ConcurrentHashMap.newKeySet();
  private static final AtomicInteger number = new AtomicInteger();
  private static volatile Thread cleaner;

  interface Task {
    void run() throws Exception;
  }

  /** What else has to go, set by the check of the exercise: before and after our containers. */
  static Task before = () -> {}, after = () -> {};

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(Docker::cleanUp));
  }

  static synchronized void cleanUp() {
    cleaner = Thread.currentThread(); // from now on nobody else starts anything
    // a build that is still going could otherwise tag its image after we looked
    for (var p : Proc.all) Proc.terminate(p);
    attempt(before);
    for (var c : containers) quietly("rm", "-f", "-v", c);
    for (var i : images) quietly("rmi", "-f", i);
    for (var n : networks) quietly("network", "rm", n);
    containers.clear();
    images.clear();
    networks.clear();
    attempt(after);
    attempt(() -> {
      if (Files.exists(Main.tmp)) Main.delete(Main.tmp);
    });
  }

  private static void attempt(Task task) {
    try {
      task.run();
    } catch (Exception e) {
      System.out.println("could not clean up: " + e);
    }
  }

  private static void quietly(String... args) {
    try {
      var command = new ArrayList<>(List.of("docker"));
      command.addAll(List.of(args));
      new ProcessBuilder(command)
          .redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
          .start()
          .waitFor();
    } catch (Exception e) {
      System.out.println("could not remove " + String.join(" ", args) + ": " + e);
    }
  }

  static List<String> command(List<String> args) {
    if (cleaner != null && cleaner != Thread.currentThread())
      throw new IllegalStateException("shutting down");
    var command = new ArrayList<>(List.of("docker"));
    command.addAll(args);
    return command;
  }

  /** Runs a docker command and returns what it printed. */
  static String run(String... args) throws Exception {
    try (var p = new Proc(command(List.of(args)))) {
      int exit = p.end();
      if (exit != 0)
        throw new IllegalStateException(
            "docker " + String.join(" ", args) + " exited with " + exit + p.tail());
      return String.join("\n", p.lines()).strip();
    }
  }

  static String image(String name) {
    var tag = PREFIX + ":" + name;
    images.add(tag);
    return tag;
  }

  static String container(String name) {
    var unique = PREFIX + "-" + name.replaceAll("[^a-z0-9]+", "-") + "-" + number.incrementAndGet();
    containers.add(unique);
    return unique;
  }

  static String network() throws Exception {
    var name = PREFIX + "-net";
    networks.add(name);
    run("network", "create", name);
    return name;
  }

  record Built(String tag, double ms, List<String> output) {}

  /** The one file that makes a base image ours. */
  static final String MARK = "lab-run";

  /**
   * The base image plus a layer with a file nobody else has. A layer of an earlier build matches by
   * the content of its files, and brings its old file times along. Steps on another parent never
   * match, so a new mark is what an empty cache would be. A label is not enough for that.
   */
  static String base(String name) throws Exception {
    var tag = PREFIX + ":base-" + name;
    if (!images.add(tag)) return tag;
    var dir = Main.directory("base-" + name);
    Files.writeString(
        dir.resolve("Dockerfile"), "FROM " + Main.baseImage() + "\nCOPY " + MARK + " /\n");
    Files.writeString(dir.resolve(MARK), tag);
    run("build", "-q", "--provenance=false", "-t", tag, dir.toString());
    return tag;
  }

  /** Builds as a machine would that has never built anything. */
  static Built fresh(String name, Path dockerfile, Path context, String... more) throws Exception {
    return build(name, base(name), dockerfile, context, more);
  }

  /** Builds from the context directory. Each name is used once, so no untagged image is left. */
  static Built build(String name, Path dockerfile, Path context, String... more) throws Exception {
    return build(name, base("run"), dockerfile, context, more);
  }

  private static Built build(
      String name, String base, Path dockerfile, Path context, String... more) throws Exception {
    var tag = image(name);
    var args = new ArrayList<>(List.of("build", "--progress=plain", "--provenance=false"));
    args.addAll(List.of("-t", tag, "-f", dockerfile.toString()));
    args.addAll(List.of("--build-arg", "BASE=" + base));
    args.addAll(List.of(more));
    args.add(context.toString());
    try (var p = new Proc(command(args))) {
      if (p.end() != 0) throw new IllegalStateException("cannot build " + name + p.tail());
      return new Built(tag, (System.nanoTime() - p.started) / 1e6, p.lines());
    }
  }

  static List<String> layers(String image) throws Exception {
    return List.of(
        run("image", "inspect", "-f", "{{range .RootFS.Layers}}{{println .}}{{end}}", image)
            .split("\\s+"));
  }

  static long size(String image) throws Exception {
    return Long.parseLong(run("image", "inspect", "-f", "{{.Size}}", image));
  }

  static String inspect(String container, String what) throws Exception {
    return run("inspect", "-f", "{{" + what + "}}", container);
  }
}
