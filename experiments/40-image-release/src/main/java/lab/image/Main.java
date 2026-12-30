package lab.image;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/// One service in three images: A the fat jar, B extracted into layers, C the same with an AOT
/// cache. What each costs to store, to push after a small change, and to start.
///
/// ```
/// LAB_PART=1 bin/lesson 40-image-release            sizes and pushes
/// LAB_PART=2 bin/lock bin/lesson 40-image-release   startup, the only part that needs the lock
/// LAB_PART=3 bin/lesson 40-image-release            is the cache used, and how to lose it
/// LAB_PART=4 bin/lesson 40-image-release            stopping, memory, passwords
/// LAB_SMALL=1 bin/lesson 40-image-release           one round, only to see that it works
/// ```
///
/// Without `LAB_PART` it runs all four, which takes about eight minutes; one part takes two to
/// three, because each start trains a cache first. `LAB_ROUNDS` changes the rounds of part 2.
/// `LAB_OPTIONAL=1` repeats part 2 with one CPU, and in part 4 trains in one step.
///
/// Needs Docker and the image named in `docker/Dockerfile`. Containers, images and the network are
/// called `lesson40-*` and removed at the end. What stays is the build cache of Docker, which this
/// program must not prune: look at it with `docker system df`.
public class Main {
  static final boolean SMALL = System.getenv("LAB_SMALL") != null;
  static final int ROUNDS =
      Integer.parseInt(System.getenv().getOrDefault("LAB_ROUNDS", SMALL ? "1" : "5"));
  static final int REQUESTS = 1000, TRAINING = 2000;
  static final String STRICT = "-XX:AOTMode=on";

  static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
  static final Path DOCKER = JAR.getParent().getParent().resolve("docker");
  static final Path FAT = DOCKER.resolve("Dockerfile.fat"), GOOD = DOCKER.resolve("Dockerfile");
  static final Instant BUILT = Instant.parse("2031-01-01T00:00:00Z");
  static Path tmp;

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    tmp = Files.createTempDirectory("lab40").toRealPath();
    int exit = 1;
    try {
      if (check != null) exit = ModernCheck.run(Path.of(check));
      else {
        experiments();
        exit = 0;
      }
    } catch (Exception e) {
      e.printStackTrace(System.out);
    } finally {
      Docker.cleanUp();
    }
    System.exit(exit);
  }

  static void experiments() throws Exception {
    var parts = System.getenv().getOrDefault("LAB_PART", "1234");
    machine();
    long start = System.nanoTime();
    prepare();
    if (parts.contains("1")) pushes();
    if (parts.contains("2")) timings();
    if (parts.contains("3")) mistakes();
    if (parts.contains("4")) running();
    machine();
    System.out.printf("-- %.0f s%n", (System.nanoTime() - start) / 1e9);
  }

  static void machine() throws Exception {
    System.out.printf(
        "Docker %s, %s, load average of the host %.2f%n",
        Docker.run("version", "-f", "{{.Server.Version}} {{.Server.Os}}/{{.Server.Arch}}"),
        Docker.run("info", "-f", "{{.Driver}}, {{.NCPU}} CPUs, {{.MemTotal}} bytes"),
        ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
  }

  // ---- what all parts need: A, B and C of version 1

  static Path context1;
  static Docker.Built a, b, c;
  static Training training;

  static void prepare() throws Exception {
    context1 = context("one", '1', BUILT);
    a = Docker.build("a1", FAT, context1);
    b = Docker.build("b1", GOOD, context1, "--target", "app");
    training = train(b.tag(), context1.resolve("app.aot"));
    c = Docker.build("c1", GOOD, context1, "--target", "cached");
    System.out.printf(
        "building: A %.1f s, B %.1f s, C the same, plus %.1f s of training with %d requests and"
            + " %.1f s for the last layer; app.aot %.1f MB%n",
        a.ms() / 1e3,
        b.ms() / 1e3,
        training.total(),
        TRAINING,
        c.ms() / 1e3,
        mb(Files.size(context1.resolve("app.aot"))));
    training.print("P9");
  }

  /**
   * A directory with a name no other run has. Docker remembers what it was sent by the last part of
   * the path, and does not ask again for a file with the same size and time: see {@link #stale}.
   */
  static Path directory(String name) throws Exception {
    return Files.createDirectory(tmp.resolve(name + "-" + Docker.PREFIX));
  }

  /** A build context: the fat jar with the given version in it and the given time. */
  static Path context(String name, char version, Instant time) throws Exception {
    var dir = directory(name);
    rewrite(JAR, dir.resolve("application.jar"), version, Duration.between(BUILT, time));
    Files.setLastModifiedTime(dir.resolve("application.jar"), FileTime.from(time));
    Files.copy(DOCKER.resolve("jvm.options"), dir.resolve("jvm.options"));
    return dir;
  }

  /** Copies the jar with one changed character, and with the service as its main class. */
  static void rewrite(Path from, Path to, char version, Duration later) throws Exception {
    try (var zip = new ZipFile(from.toFile());
        var out = new ZipOutputStream(Files.newOutputStream(to))) {
      for (var entry : Collections.list(zip.entries())) {
        var content = zip.getInputStream(entry).readAllBytes();
        if (entry.getName().equals("BOOT-INF/classes/lab/image/App$Version.class"))
          content = replace(content, "version-1", "version-" + version);
        if (entry.getName().equals("META-INF/MANIFEST.MF"))
          content = replace(content, "Start-Class: lab.image.Main", "Start-Class: lab.image.App");
        // a new build gives everything except the libraries a new time inside the jar
        if (!entry.getName().startsWith("BOOT-INF/lib/"))
          entry.setTime(entry.getTime() + later.toMillis());
        put(out, entry, content);
      }
    }
  }

  /** A digit from 3 to 9 that compresses as well as the 1, so that the jar keeps its size. */
  static char sameSize() throws Exception {
    try (var zip = new ZipFile(JAR.toFile())) {
      var name = "BOOT-INF/classes/lab/image/App$Version.class";
      var one = zip.getInputStream(zip.getEntry(name)).readAllBytes();
      for (char c = '3'; c <= '9'; c++)
        if (deflated(replace(one, "version-1", "version-" + c)) == deflated(one)) return c;
      throw new IllegalStateException("no digit keeps the size");
    }
  }

  private static int deflated(byte[] content) throws Exception {
    var deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
    deflater.setInput(content);
    deflater.finish();
    int size = deflater.deflate(new byte[content.length + 100]);
    deflater.end();
    return size;
  }

  static void put(ZipOutputStream out, ZipEntry like, byte[] content) throws Exception {
    var copy = new ZipEntry(like.getName());
    copy.setTime(like.getTime());
    copy.setMethod(like.getMethod());
    if (like.getMethod() == ZipEntry.STORED) { // the libraries inside a fat jar must stay stored
      var crc = new CRC32();
      crc.update(content);
      copy.setCrc(crc.getValue());
      copy.setSize(content.length);
    }
    out.putNextEntry(copy);
    out.write(content);
    out.closeEntry();
  }

  private static byte[] replace(byte[] content, String from, String to) {
    var text = new String(content, StandardCharsets.ISO_8859_1);
    if (!text.contains(from)) throw new IllegalStateException("no " + from);
    return text.replace(from, to).getBytes(StandardCharsets.ISO_8859_1);
  }

  /** What one training container needed. "Own" is memory that is not backed by a file. */
  record Step(double seconds, int exit, boolean oom, long own, long peak) {
    @Override
    public String toString() {
      return "%.1f s, own memory at most %.0f MB, with files %.0f MB, exit code %d%s"
          .formatted(seconds, mb(own), mb(peak), exit, oom ? ", killed for memory" : "");
    }
  }

  record Training(double ready, double requests, long serving, Step record, Step create) {
    double total() {
      return record.seconds() + create.seconds();
    }

    void print(String id) {
      System.out.printf(
          "%s   record: ready after %.1f s, requests %.1f s, own memory by then %.0f MB; in all %s%n",
          id, ready, requests, mb(serving), record);
      if (create != null) System.out.printf("%s   create: %s%n", id, create);
    }
  }

  /** Runs the image itself once, so that files, paths and the JVM are those of production. */
  static Training train(String image, Path cache) throws Exception {
    var t = train(image, cache, Box.limits("2", "1g"));
    if (t.create() == null || t.create().exit() != 0)
      throw new IllegalStateException("training failed: " + t);
    return t;
  }

  /// The two steps of JEP 483. One step with `-XX:AOTCacheOutput` would need the memory of both at
  /// the same time, which does not fit into 1 GiB here.
  static Training train(String image, Path cache, List<String> limits, String... jvm)
      throws Exception {
    Files.deleteIfExists(cache); // never carry on with the one of the last release
    var configuration = cache.resolveSibling(cache.getFileName() + "conf");
    var options = new ArrayList<>(limits);
    options.addAll(List.of("-p", "127.0.0.1::8080", "--entrypoint", "java"));
    var args = new ArrayList<>(List.of("@jvm.options", "-XX:AOTMode=record"));
    args.add("-XX:AOTConfiguration=/tmp/app.aotconf");
    args.addAll(List.of(jvm));
    args.addAll(List.of("-jar", "application.jar"));
    Step record;
    double ready, requests;
    long serving;
    try (var box = new Box("record", image, options, args.toArray(String[]::new));
        var meter = new Meter(box)) {
      box.ready();
      ready = (System.nanoTime() - box.p.started) / 1e9;
      requests = Load.run("127.0.0.1", box.port(), TRAINING).allMs() / 1e3;
      serving = meter.own();
      // the default of 10 seconds is meant for a service, not for writing a file of 100 MB
      var stopped = box.stop(60);
      record = meter.step(stopped.exit());
      if (stopped.exit() != 143) return new Training(ready, requests, serving, record, null);
      Docker.run("cp", box.name + ":/tmp/app.aotconf", configuration.toString());
    }
    var name = Docker.container("create");
    var command = new ArrayList<>(List.of("create", "--name", name, "--user", "0"));
    command.addAll(limits);
    command.addAll(List.of("--entrypoint", "java", image, "@jvm.options", "-XX:AOTMode=create"));
    command.add("-XX:AOTConfiguration=/tmp/app.aotconf");
    command.addAll(List.of("-XX:AOTCache=/tmp/app.aot", "-jar", "application.jar"));
    Docker.run(command.toArray(String[]::new));
    Docker.run("cp", configuration.toString(), name + ":/tmp/app.aotconf");
    Files.delete(configuration);
    try (var box = new Box(name);
        var meter = new Meter(box)) {
      int exit = box.p.end();
      if (exit == 0) Docker.run("cp", name + ":/tmp/app.aot", cache.toString());
      else System.out.println("create failed" + box.p.tail());
      return new Training(ready, requests, serving, record, meter.step(exit));
    }
  }

  /** Asks the kernel for the memory of a container every few milliseconds. */
  static class Meter implements AutoCloseable {
    private final Box box;
    private final Proc p;

    Meter(Box box) throws Exception {
      this.box = box;
      while (!state().matches("running|exited")) Thread.sleep(20);
      var loop =
          "cd /sys/fs/cgroup; while cat memory.peak && grep '^anon ' memory.stat; do sleep 0.05;"
              + " done";
      p = new Proc(Docker.command(List.of("exec", box.name, "sh", "-c", loop)));
      p.drain();
    }

    /** Empty as long as docker has not created it. */
    private String state() throws Exception {
      return Docker.run(
          "ps", "-a", "--filter", "name=^" + box.name + "$", "--format", "{{.State}}");
    }

    private long max(String start) {
      return p.lines().stream()
          .filter(l -> l.matches(start + "\\d+"))
          .mapToLong(l -> Long.parseLong(l.substring(start.length())))
          .max()
          .orElse(0);
    }

    long own() {
      return max("anon ");
    }

    Step step(int exit) throws Exception {
      double seconds = (System.nanoTime() - box.p.started) / 1e9;
      boolean oom = Docker.inspect(box.name, ".State.OOMKilled").equals("true");
      return new Step(seconds, exit, oom, own(), max(""));
    }

    @Override
    public void close() throws Exception {
      p.close();
    }
  }

  static double mb(long bytes) {
    return bytes / 1e6;
  }

  // ---- 1

  static void pushes() throws Exception {
    System.out.println("\n== 1. What an image weighs, and what a new release has to push ==");
    System.out.println("MB are millions of bytes, as docker prints them");
    int below = Docker.layers(Docker.base("run")).size();
    for (var i :
        Map.of("A", a, "B", b, "C", c).entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .toList()) {
      var layers = Layer.of(i.getValue().tag());
      var own = layers.subList(below, layers.size());
      System.out.printf(
          "P1 %s unpacked %.1f MB (docker image inspect), of which above the base image %.1f;"
              + " gzipped %.1f MB, of which above the base image %.1f%n",
          i.getKey(),
          mb(Docker.size(i.getValue().tag())),
          mb(own.stream().mapToLong(Main::unpacked).sum()),
          mb(gzip(layers)),
          mb(gzip(own)));
    }
    var layers = Layer.of(c.tag());
    for (var layer : layers.subList(below, layers.size()))
      System.out.printf(
          "P1   layer of C: %7.3f MB unpacked, %7.3f gzipped, %s%n",
          mb(unpacked(layer)), mb(layer.gzip()), describe(layer));

    // one changed character, an hour later
    var context2 = context("two", '2', BUILT.plus(Duration.ofHours(1)));
    var a2 = Docker.build("a2", FAT, context2);
    var b2 = Docker.build("b2", GOOD, context2, "--target", "app");
    var again = train(b2.tag(), context2.resolve("app.aot"));
    var c2 = Docker.build("c2", GOOD, context2, "--target", "cached");
    System.out.printf(
        "P2 building version 2: A %.1f s, B %.1f s, C the same plus %.1f s of training and %.1f s"
            + " for the last layer%n",
        a2.ms() / 1e3, b2.ms() / 1e3, again.total(), c2.ms() / 1e3);
    long pushA = push("P2 A", a, a2), pushB = push("P2 B", b, b2), pushC = push("P2 C", c, c2);
    System.out.printf(
        "P2 pushed after one changed line: A %.3f MB, B %.3f MB, C %.3f MB; C is %.0f%% of A and"
            + " %.0f times B%n",
        mb(pushA), mb(pushB), mb(pushC), 100.0 * pushC / pushA, (double) pushC / pushB);

    // what a build machine that always starts empty does to a release
    var empty = new String[] {"--target", "app"};
    var fresh = Docker.fresh("empty1", GOOD, context1, empty);
    push(
        "P3 the same jar twice, both on an empty cache",
        fresh,
        Docker.fresh("empty2", GOOD, context1, empty));
    var next = Docker.fresh("empty3", GOOD, context2, empty);
    push("P3 version 1, then version 2, both on an empty cache", fresh, next);
    differences(fresh.tag(), next.tag());

    // project.build.outputTimestamp in the pom gives the entries and the jar a fixed time
    var reproducible = context("reproducible", '2', BUILT);
    for (int i = 1; i <= 4; i++) {
      var built = Docker.fresh("fixed" + i, GOOD, reproducible, empty);
      push("P3 the same, the jar built with a fixed outputTimestamp, build " + i, fresh, built);
      differences(fresh.tag(), built.tag());
    }
    var epoch = "SOURCE_DATE_EPOCH=" + BUILT.plus(Duration.ofDays(30)).getEpochSecond();
    var arg = new String[] {"--target", "app", "--build-arg", epoch};
    push(
        "P3 without it, but with a fixed --build-arg SOURCE_DATE_EPOCH",
        Docker.fresh("epoch1", GOOD, context1, arg),
        Docker.fresh("epoch2", GOOD, context2, arg));
  }

  static String baseImage() throws Exception {
    return Files.readAllLines(GOOD).stream()
        .filter(l -> l.startsWith("ARG BASE="))
        .findFirst()
        .orElseThrow()
        .substring(9);
  }

  static long unpacked(Layer layer) {
    return layer.files().values().stream().mapToLong(Layer.File::size).sum();
  }

  static long gzip(List<Layer> layers) {
    return layers.stream().mapToLong(Layer::gzip).sum();
  }

  static String describe(Layer layer) {
    var names = layer.files().keySet().stream().filter(n -> !n.endsWith("/")).toList();
    return names.size() == 1
        ? names.getFirst()
        : names.size() + " files" + (names.isEmpty() ? "" : ", such as " + names.getFirst());
  }

  /** Counts the layers of the second image that a registry holding the first one does not have. */
  static long push(String id, Docker.Built before, Docker.Built after) throws Exception {
    var there = new HashSet<>(Docker.layers(before.tag()));
    var layers =
        Layer.of(after.tag()).stream().filter(l -> !l.files().containsKey(Docker.MARK)).toList();
    var fresh = layers.stream().filter(l -> !there.contains(l.id())).toList();
    System.out.printf(
        "%s: %d of %d layers are new, %.3f MB gzipped: %s%n",
        id,
        fresh.size(),
        layers.size(),
        mb(gzip(fresh)),
        fresh.stream().map(Main::describe).collect(Collectors.joining(" | ")));
    return gzip(fresh);
  }

  /** For layers with another id: is it the content of a file, or only its time? */
  static void differences(String before, String after) throws Exception {
    var one = Layer.of(before);
    var two = Layer.of(after);
    for (int i = 0; i < two.size(); i++) {
      if (one.get(i).id().equals(two.get(i).id())) continue;
      if (two.get(i).files().containsKey(Docker.MARK)) continue;
      var x = one.get(i).files();
      var y = two.get(i).files();
      var names = new HashSet<>(x.keySet());
      names.addAll(y.keySet());
      var content =
          names.stream()
              .filter(
                  n -> !x.containsKey(n) || !y.containsKey(n) || x.get(n).crc() != y.get(n).crc())
              .toList();
      var times =
          names.stream()
              .filter(n -> !content.contains(n) && x.get(n).seconds() != y.get(n).seconds())
              .sorted()
              .map(n -> n + " " + x.get(n).seconds() + " -> " + y.get(n).seconds())
              .toList();
      System.out.printf(
          "     layer %d (%s): other content in %s, only another time in %s%n",
          i, describe(two.get(i)), content, times);
    }
  }

  // ---- 2

  record Sample(double container, double jvm, double host, double first, double all) {}

  static void timings() throws Exception {
    System.out.printf("%n== 2. Starting the three images, %d rounds ==%n", ROUNDS);
    System.out.println("container: docker creates it until its process starts (Docker's clock)");
    System.out.println("JVM: from there until the service is ready (the same clock)");
    System.out.println("host: docker run until READY arrives here, a cross check");
    var images = new LinkedHashMap<String, String>();
    images.put("A fat jar", a.tag());
    images.put("B layers", b.tag());
    images.put("C layers and cache", c.tag());
    System.out.println("P6 proof, separate runs with a log of all classes:");
    for (var i : images.entrySet()) {
      var log = "JAVA_TOOL_OPTIONS=-Xlog:class+load:file=" + Box.CLASS_LOG;
      try (var box = new Box("proof", i.getValue(), Box.limits("2", "512m", "-e", log))) {
        box.ready();
        var s = box.sources();
        System.out.printf("P6   %-19s %s%n", i.getKey(), s);
        if (i.getKey().startsWith("C") != s.appCached() > 5000)
          throw new IllegalStateException("not what this variant is meant to show");
      }
    }
    var net = Docker.network();
    // the load generator runs next to the service, because the way through the port of the host
    // would add its own delay to every request
    try (var loader =
        new Box(
            "loader",
            b.tag(),
            Box.limits("1", "128m", "-i", "--network", net, "--entrypoint", "java"),
            "-Xmx32m",
            "-XX:+UseSerialGC",
            "-cp",
            "application.jar",
            "lab.image.Load")) {
      if (loader.p.await("LOADER") == null) throw new IllegalStateException(loader.p.tail());
      rounds("2", net, loader, images, ROUNDS);
      if (System.getenv("LAB_OPTIONAL") != null)
        rounds("1", net, loader, images, SMALL ? 1 : Math.min(ROUNDS, 3));
    }
  }

  static void rounds(String cpus, String net, Box loader, Map<String, String> images, int rounds)
      throws Exception {
    // one round that does not count: it fills the file cache and warms up the load generator
    for (var image : images.values()) measure(image, cpus, net, loader);
    var samples = new LinkedHashMap<String, List<Sample>>();
    for (var name : images.keySet()) samples.put(name, new ArrayList<>());
    for (int round = 0; round < rounds; round++) {
      var order = new ArrayList<>(images.keySet());
      Collections.rotate(order, round);
      if (round % 2 == 1) Collections.reverse(order);
      for (var name : order) samples.get(name).add(measure(images.get(name), cpus, net, loader));
    }
    System.out.println("P4 --cpus=" + cpus + " --memory=512m, G1, heap 256 MB, all in ms");
    var metrics = new LinkedHashMap<String, ToDoubleFunction<Sample>>();
    metrics.put("container", Sample::container);
    metrics.put("JVM", Sample::jvm);
    metrics.put("host", Sample::host);
    metrics.put("first request", Sample::first);
    metrics.put("first " + REQUESTS, Sample::all);
    metrics.forEach((name, metric) -> table(name, samples, metric));
    var names = List.copyOf(images.keySet());
    compare("P4 P5", names.get(0), names.get(1), samples, metrics);
    compare("P4 P5", names.get(1), names.get(2), samples, metrics);
  }

  static Sample measure(String image, String cpus, String net, Box loader) throws Exception {
    try (var box = new Box("run", image, Box.limits(cpus, "512m", "--network", net))) {
      long ready = Long.parseLong(box.ready()[0]);
      double host = (System.nanoTime() - box.p.started) / 1e6;
      var load = loader.p.ask(box.name + ":8080:" + REQUESTS, "LOAD ").split(" ");
      var created = Instant.parse(Docker.inspect(box.name, ".Created"));
      var started = Instant.parse(Docker.inspect(box.name, ".State.StartedAt"));
      return new Sample(
          Duration.between(created, started).toNanos() / 1e6,
          Duration.between(started, Instant.ofEpochMilli(ready)).toNanos() / 1e6,
          host,
          Double.parseDouble(load[0]),
          Double.parseDouble(load[1]));
    }
  }

  static double[] sorted(List<Sample> samples, ToDoubleFunction<Sample> metric) {
    return samples.stream().mapToDouble(metric).sorted().toArray();
  }

  static void table(
      String what, Map<String, List<Sample>> samples, ToDoubleFunction<Sample> metric) {
    System.out.println("   " + what);
    samples.forEach((name, list) -> {
      var s = sorted(list, metric);
      System.out.printf(
          "     %-19s median %6.0f, range %6.0f to %6.0f, rounds %s%n",
          name,
          s[s.length / 2],
          s[0],
          s[s.length - 1],
          list.stream()
              .map(x -> "%.0f".formatted(metric.applyAsDouble(x)))
              .collect(Collectors.joining(" ")));
    });
  }

  static void compare(
      String id,
      String from,
      String to,
      Map<String, List<Sample>> samples,
      Map<String, ToDoubleFunction<Sample>> metrics) {
    var text = new ArrayList<String>();
    metrics.forEach((name, metric) -> {
      double[] x = sorted(samples.get(from), metric), y = sorted(samples.get(to), metric);
      boolean apart = x[x.length - 1] < y[0] || y[y.length - 1] < x[0];
      double m = x[x.length / 2], n = y[y.length / 2];
      text.add(
          name
              + " "
              + (x.length < 3
                  ? "too few rounds"
                  : apart
                      ? "%+.0f ms (%+.0f%%)".formatted(n - m, (n - m) / m * 100)
                      : "no difference"));
    });
    System.out.printf("%s %s -> %s: %s%n", id, from, to, String.join(", ", text));
  }

  // ---- 3

  static final String END = "\nUSER 10001\n";

  static void mistakes() throws Exception {
    System.out.println("\n== 3. Is the cache used, and how is it lost ==");
    var c1 = c.tag();
    row("P6", "the good image", c1);

    // the opposite: Docker compares contents and ignores times
    var touched = directory("touched");
    link(context1, touched);
    Files.setLastModifiedTime(
        touched.resolve("application.jar"), FileTime.from(BUILT.plus(Duration.ofDays(1))));
    var same = Docker.build("touched", GOOD, touched);
    System.out.println(
        "P7 only the time of the jar in the context changed: the image has "
            + (Docker.layers(same.tag()).equals(Docker.layers(c1)) ? "the same" : "other")
            + " layers");
    differences(c1, same.tag());

    build(
        "P6",
        "all files copied to another directory",
        """
        FROM %s
        COPY --from=%s /application /srv/orders
        WORKDIR /srv/orders
        USER 10001
        ENTRYPOINT ["java", "@jvm.options", "-XX:AOTCache=app.aot", "-jar", "application.jar"]
        """
            .formatted(baseImage(), c1));
    build("P6", "RUN touch", "FROM " + c1 + "\nUSER 0\nRUN touch application.jar" + END);
    build(
        "P6",
        "RUN cp without -p",
        "FROM " + c1 + "\nUSER 0\nRUN cp application.jar x && mv x application.jar" + END);
    var good = Files.readString(GOOD);
    var denver = good.replace("RUN java -Djarmode", "RUN TZ=America/Denver java -Djarmode");
    if (denver.equals(good)) throw new IllegalStateException("nothing replaced");
    build("P6", "extracted again in another time zone", denver);
    build("P6", "built again on an empty cache", good, true);

    // the files of the image, the same version of Java, but trained on the machine of a developer
    var laptop = directory("laptop");
    link(context1, laptop);
    onThisMachine(laptop.resolve("app.aot"));
    row(
        "P6",
        "trained with " + System.getProperty("java.vendor.version") + " on this machine",
        Docker.build("laptop", GOOD, laptop).tag());

    System.out.println("P7 now the code changes, and the cache of version 1 is still lying around");
    var later = context("later", '2', BUILT.plus(Duration.ofHours(1)));
    Files.copy(context1.resolve("app.aot"), later.resolve("app.aot"));
    row("P7", "trained outside, forgot to train again", Docker.build("later", GOOD, later).tag());
    // This is what project.build.outputTimestamp does: every build gives the jar the same time.
    // Another digit than the step before, or its layer would match, and bring its time along.
    var fixed = context("fixed", sameSize(), BUILT);
    Files.copy(context1.resolve("app.aot"), fixed.resolve("app.aot"));
    var fixedImage = Docker.build("fixed", GOOD, fixed);
    var before = applicationJar(b.tag());
    var after = applicationJar(fixedImage.tag());
    System.out.printf(
        "P7 application.jar before %s, after %s, the new one contains version-%s%n",
        before, after, sameSize());
    if (before.size() != after.size()
        || before.seconds() != after.seconds()
        || before.crc() == after.crc())
      throw new IllegalStateException("size and time must match, the content must not");
    row("P7", "the same with a fixed outputTimestamp", fixedImage.tag());

    // the training inside docker build: the network of the container is all it needs here
    var inside =
        good.replace(
            "FROM app AS cached\nCOPY app.aot ./",
            """
            FROM app AS trained
            USER 0
            RUN echo "SEES $(nproc) CPUs, memory.max $(cat /sys/fs/cgroup/memory.max)"; \\
                java @jvm.options -XX:AOTMode=record -XX:AOTConfiguration=/tmp/conf \\
                  -jar application.jar & pid=$!; \\
                java -Xmx32m -cp application.jar lab.image.Load 127.0.0.1 8080 2000; \\
                kill $pid; wait $pid; test $? -eq 143 && \\
                java @jvm.options -XX:AOTMode=create -XX:AOTConfiguration=/tmp/conf \\
                  -XX:AOTCache=app.aot -jar application.jar
            FROM app AS cached
            COPY --from=trained /application/app.aot ./\
            """);
    if (inside.equals(good)) throw new IllegalStateException("nothing replaced");
    var file = Files.writeString(tmp.resolve("Dockerfile.inside"), inside);
    var one = Docker.build("inside1", file, context1);
    System.out.printf(
        "P7 training in a RUN step, version 1: %.1f s, it %s%n",
        one.ms() / 1e3,
        one.output().stream()
            .filter(l -> l.matches("#\\d+ [\\d.]+ SEES .*"))
            .findFirst()
            .map(l -> l.replaceFirst(".*SEES", "sees"))
            .orElse("said nothing, the step was cached"));
    row("P7", "trained inside, version 1", one.tag());
    var two = Docker.build("inside2", file, fixed);
    System.out.printf(
        "P7 the next version with a fixed outputTimestamp: %.1f s, the RUN step %s%n",
        two.ms() / 1e3,
        two.output().stream().anyMatch(l -> l.contains(" SEES ")) ? "ran again" : "was cached");
    row("P7", "trained inside, the next version", two.tag());

    stale();

    // last, because Docker now keeps a layer with these times and would use it for later builds
    build("P6", "both, another time zone and an empty cache", denver, true);
  }

  /** The next build from the same directory: other code, but the jar has the same size and time. */
  static void stale() throws Exception {
    var context = context("stale", '1', BUILT);
    var jar = context.resolve("application.jar");
    long size = Files.size(jar);
    var plain = new String[] {"--target", "app"};
    Docker.build("stale1", GOOD, context, plain);
    Files.move(
        context("next", sameSize(), BUILT).resolve("application.jar"),
        jar,
        StandardCopyOption.REPLACE_EXISTING);
    if (Files.size(jar) != size || !Files.getLastModifiedTime(jar).equals(FileTime.from(BUILT)))
      throw new IllegalStateException("size and time must match");
    says("P7 docker build, same directory, jar with new code and the same size and time", plain);
    says("P7 the same with --no-cache", "--target", "app", "--no-cache");
    Files.setLastModifiedTime(jar, FileTime.from(BUILT.plusSeconds(60)));
    says("P7 the same after touch application.jar", plain);
  }

  private static void says(String what, String... options) throws Exception {
    var dir = tmp.resolve("stale-" + Docker.PREFIX);
    var image = Docker.build("stale" + ++variant, GOOD, dir, options);
    try (var box = new Box("stale", image.tag(), Box.limits("2", "512m"))) {
      System.out.printf(
          "%s: the jar has version-%s, the image says %s%n", what, sameSize(), box.ready()[1]);
    }
  }

  static Layer.File applicationJar(String image) throws Exception {
    return Layer.of(image).stream()
        .flatMap(l -> l.files().entrySet().stream())
        .filter(e -> e.getKey().equals("application/application.jar"))
        .findFirst()
        .orElseThrow()
        .getValue();
  }

  static void link(Path from, Path to) throws Exception {
    for (var name : List.of("application.jar", "jvm.options", "app.aot"))
      Files.copy(from.resolve(name), to.resolve(name), StandardCopyOption.COPY_ATTRIBUTES);
  }

  static void onThisMachine(Path cache) throws Exception {
    Files.delete(cache);
    var name = Docker.container("files");
    Docker.run("create", "--name", name, "--memory", "64m", "--cpus", "1", b.tag());
    var files = tmp.resolve("files");
    Docker.run("cp", "-a", name + ":/application", files.toString());
    Docker.run("rm", name);
    var java = Path.of(System.getProperty("java.home"), "bin/java").toString();
    var command =
        List.of(
            java,
            "@jvm.options",
            "-XX:AOTCacheOutput=" + cache,
            "-Dspring.context.exit=onRefresh",
            "-jar",
            "application.jar");
    try (var p = new Proc(files, Map.of(), command)) {
      p.end();
      if (!Files.exists(cache)) throw new IllegalStateException(p.tail());
    }
  }

  static int variant;

  static void build(String id, String what, String dockerfile) throws Exception {
    build(id, what, dockerfile, false);
  }

  static void build(String id, String what, String dockerfile, boolean empty) throws Exception {
    var file = Files.writeString(tmp.resolve("Dockerfile." + ++variant), dockerfile);
    var name = "variant" + variant;
    var built = empty ? Docker.fresh(name, file, context1) : Docker.build(name, file, context1);
    row(id, what, built.tag());
  }

  /** Strict first. If that works, the classes are counted, if not, the default mode is tried. */
  static void row(String id, String what, String image) throws Exception {
    var log = "JAVA_TOOL_OPTIONS=" + STRICT + " -Xlog:class+load:file=" + Box.CLASS_LOG;
    try (var box = new Box("strict", image, Box.limits("2", "512m", "-e", log))) {
      var line = box.p.await("READY");
      if (line != null) {
        box.p.drain();
        System.out.printf(
            "%s %-42s strict: starts, %d lines about it, code says %s, %s%n",
            id, what, messages(box).size(), line.split(" ")[1], box.sources());
        return;
      }
      System.out.printf("%s %-42s strict: exit code %d%n", id, what, box.p.end());
    }
    try (var box = new Box("default", image, Box.limits("2", "512m"))) {
      var version = box.ready()[1];
      var messages = messages(box);
      System.out.printf(
          "%s   default mode: starts, code says %s, %d lines about it, such as:%n",
          id, version, messages.size());
      messages.stream()
          .limit(2)
          .forEach(m -> System.out.println("       " + m.replaceFirst("^\\[[^]]*]", "")));
    }
  }

  static List<String> messages(Box box) {
    return box.p.lines().stream().filter(l -> l.contains("[aot]")).toList();
  }

  // ---- 4

  static void running() throws Exception {
    System.out.println("\n== 4. Stopping, memory, passwords ==");
    var plain = "[\"java\", \"@jvm.options\", \"-jar\", \"application.jar\"]";
    var context = directory("scripts");
    script(context.resolve("plain.sh"), "");
    script(context.resolve("exec.sh"), "exec ");
    stop("ENTRYPOINT " + plain, b.tag());
    stop(
        "ENTRYPOINT java @jvm.options ...",
        context,
        "ENTRYPOINT java @jvm.options -jar application.jar");
    stop(
        "a script without exec",
        context,
        "COPY plain.sh ./\nENTRYPOINT [\"/application/plain.sh\"]");
    stop("a script with exec", context, "COPY exec.sh ./\nENTRYPOINT [\"/application/exec.sh\"]");

    for (var x : List.of("1 512m", "2 512m", "2 2g", "2 512m -XX:MaxRAMPercentage=50")) {
      var w = x.split(" ");
      var options = Box.limits(w[0], w[1], "--entrypoint", "java");
      var args = new ArrayList<>(List.of("-XX:+PrintFlagsFinal", "-version"));
      if (w.length > 2) args.addFirst(w[2]);
      try (var box = new Box("flags", b.tag(), options, args.toArray(String[]::new))) {
        box.p.end();
        var flags =
            box.p.lines().stream()
                .map(String::strip)
                .filter(l ->
                    l.matches("bool Use(G1|Serial|Parallel)GC += true.*|size_t MaxHeapSize .*"))
                .map(l -> l.replaceAll("\\s+", " ").replaceAll("^(bool|size_t) | \\{.*", ""))
                .collect(Collectors.joining(", "));
        System.out.printf(
            "P9 --cpus=%s --memory=%s%s, %s: %s%n",
            w[0],
            w[1],
            w.length > 2 ? " " + w[2] : "",
            w.length > 2 ? "one option" : "no options",
            flags);
      }
    }

    // two passwords nobody could guess, one in the environment and one on the command line
    var secrets = List.of(secret(), secret());
    var limits = Box.limits("2", "1g", "-e", "LAB_ONE=" + secrets.get(0));
    var leak = tmp.resolve("leak.aot");
    var t = train(b.tag(), leak, limits, "-Dlab.two=" + secrets.get(1));
    var bytes = Files.readAllBytes(leak);
    System.out.printf(
        "P2 the same image trained twice: %s, %.1f and %.1f MB%n",
        Files.mismatch(leak, context1.resolve("app.aot")) < 0 ? "the same file" : "another file",
        mb(Files.size(context1.resolve("app.aot"))),
        mb(bytes.length));
    System.out.printf(
        "P9 found in app.aot: password from -e %s, password from -D %s, as a control the name of an"
            + " entity class %s%n",
        found(bytes, secrets.get(0)), found(bytes, secrets.get(1)), found(bytes, "QuoteRow"));
    for (var image : List.of(b, c)) {
      var published = Box.limits("2", "512m", "-p", "127.0.0.1::8080");
      try (var box = new Box("serving", image.tag(), published);
          var meter = new Meter(box)) {
        box.ready();
        Load.run("127.0.0.1", box.port(), TRAINING);
        Thread.sleep(300);
        System.out.printf(
            "P9 %s just serving the same requests in 512 MiB: own memory %.0f MB, of which the heap"
                + " can be 268%n",
            image == b ? "B" : "C", mb(meter.own()));
      }
    }
    System.out.println("P9 the training above, with --memory=1g for each step:");
    t.print("P9");
    System.out.println("P9 the same with --memory=512m:");
    train(b.tag(), tmp.resolve("small.aot"), Box.limits("2", "512m")).print("P9");
    if (System.getenv("LAB_OPTIONAL") != null) oneStep();

    var third = secret();
    var file =
        Files.writeString(
            tmp.resolve("Dockerfile.arg"),
            "FROM " + b.tag() + "\nARG PASSWORD\nRUN test -n \"$PASSWORD\"\n");
    var arg = Docker.build("arg", file, context, "--build-arg", "PASSWORD=" + third);
    System.out.println(
        "P9 a password passed as --build-arg, in docker history: "
            + Docker.run("history", "--no-trunc", arg.tag()).contains(third));
  }

  static void script(Path file, String exec) throws Exception {
    Files.writeString(
        file, "#!/bin/sh\necho starting\n" + exec + "java @jvm.options -jar application.jar\n");
    file.toFile().setExecutable(true, false);
  }

  static void stop(String what, Path context, String entrypoint) throws Exception {
    var file =
        Files.writeString(
            tmp.resolve("Dockerfile.stop" + ++variant),
            "FROM " + b.tag() + "\n" + entrypoint + "\n");
    stop(what, Docker.build("stop" + variant, file, context).tag());
  }

  static void stop(String what, String image) throws Exception {
    try (var box = new Box("stop", image, Box.limits("2", "512m"))) {
      box.ready();
      var first = box.exec("cat", "/proc/1/cmdline").replace('\0', ' ').strip();
      var user = box.exec("id", "-u");
      var s = box.stop(10);
      System.out.printf(
          "P8 %-34s process 1 is \"%s\", user %s, docker stop %.1f s, exit code %d, %s%n",
          what.length() > 34 ? what.substring(0, 34) : what,
          first,
          user,
          s.seconds(),
          s.exit(),
          box.p.lines().stream().anyMatch(l -> l.startsWith("CLOSED"))
              ? "closed in good order"
              : "never closed");
    }
  }

  /** The short form of JEP 514 keeps the first JVM alive while the second one creates the cache. */
  static void oneStep() throws Exception {
    var options = Box.limits("2", "1g", "-p", "127.0.0.1::8080", "--entrypoint", "java");
    try (var box =
            new Box(
                "one",
                b.tag(),
                options,
                "@jvm.options",
                "-XX:AOTCacheOutput=/tmp/app.aot",
                "-jar",
                "application.jar");
        var meter = new Meter(box)) {
      box.ready();
      Load.run("127.0.0.1", box.port(), TRAINING);
      System.out.println(
          "P9 one step with -XX:AOTCacheOutput and --memory=1g: "
              + meter.step(box.stop(60).exit()));
    }
  }

  static String secret() {
    return "pw" + Long.toHexString(new java.security.SecureRandom().nextLong() | 1L << 62);
  }

  static boolean found(byte[] bytes, String word) {
    // Java keeps such strings as Latin-1, or as UTF-16 if it has to
    return contains(bytes, word.getBytes(StandardCharsets.ISO_8859_1))
        || contains(bytes, word.getBytes(StandardCharsets.UTF_16LE));
  }

  private static boolean contains(byte[] bytes, byte[] word) {
    outer:
    for (int i = 0; i <= bytes.length - word.length; i++) {
      for (int k = 0; k < word.length; k++) if (bytes[i + k] != word[k]) continue outer;
      return true;
    }
    return false;
  }

  static void delete(Path directory) throws IOException {
    try (var files = Files.walk(directory)) {
      for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
    }
  }
}
