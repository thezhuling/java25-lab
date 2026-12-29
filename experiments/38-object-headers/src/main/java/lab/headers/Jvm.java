package lab.headers;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.tools.attach.VirtualMachine;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/** A child JVM and the questions to ask it, without any code of ours inside it. */
class Jvm implements AutoCloseable {
  static final Set<Process> all = ConcurrentHashMap.newKeySet();
  static final String JAR =
      Path.of(System.getProperty("java.class.path").split(":")[0]).toAbsolutePath().toString();

  static {
    Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly)));
  }

  final Process process;
  final Path log = Files.createTempFile("lab38", ".log");
  private JMXConnector connector;

  Jvm(List<String> arguments) throws Exception {
    log.toFile().deleteOnExit();
    var command = new ArrayList<String>();
    command.add(tool("java"));
    command.addAll(arguments);
    process =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    all.add(process);
  }

  static String tool(String name) {
    return Path.of(System.getProperty("java.home"), "bin", name).toString();
  }

  String log() throws Exception {
    return Files.readString(log);
  }

  /** Runs one of the small programs in this jar to its end and returns its "R key=value" lines. */
  static List<Map<String, String>> results(List<String> options, String... args) throws Exception {
    return results(JAR, options, args);
  }

  static List<Map<String, String>> results(String classpath, List<String> options, String... args)
      throws Exception {
    var command = new ArrayList<>(options);
    command.addAll(List.of("-cp", classpath, "lab.headers.Main"));
    command.addAll(List.of(args));
    try (var child = new Jvm(command)) {
      if (child.process.waitFor() != 0) throw new IllegalStateException(child.log());
      var results = new ArrayList<Map<String, String>>();
      for (var line : child.log().lines().toList()) {
        if (!line.startsWith("R ")) {
          if (line.contains("UseCompressedClassPointers") || line.contains("ompact object headers"))
            results.add(Map.of("warning", line));
          continue;
        }
        var map = new HashMap<String, String>();
        for (var pair : line.substring(2).split(" "))
          map.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
        results.add(map);
      }
      return results;
    }
  }

  /** Waits until the log contains the pattern. */
  String await(String pattern) throws Exception {
    for (int i = 0; i < 1200; i++) {
      var m = Pattern.compile(pattern).matcher(log());
      if (m.find()) return m.group(1);
      if (!process.isAlive()) break;
      Thread.sleep(50);
    }
    var lines = log().lines().toList();
    throw new IllegalStateException(
        "did not start\n"
            + String.join("\n", lines.subList(Math.max(0, lines.size() - 15), lines.size())));
  }

  record Count(long count, long bytes) {}

  /** One line of the class histogram of this JVM. It runs a full collection first. */
  static Count histogram(String name) throws Exception {
    return line(
        (String)
            ManagementFactory.getPlatformMBeanServer()
                .invoke(
                    new ObjectName("com.sun.management:type=DiagnosticCommand"),
                    "gcClassHistogram",
                    new Object[] {new String[0]},
                    new String[] {String[].class.getName()}),
        name);
  }

  private static Count line(String histogram, String name) {
    var m =
        Pattern.compile(
                "(?m)^\\s*(?:\\d+:|(?=Total))\\s*"
                    + (name.equals("Total")
                        ? "Total\\s+(\\d+)\\s+(\\d+)"
                        : "(\\d+)\\s+(\\d+)\\s+" + Pattern.quote(name) + "(?:\\s|$)"))
            .matcher(histogram);
    return m.find()
        ? new Count(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)))
        : new Count(0, 0);
  }

  /** Objects alive in the child, the sum of the class histogram. Twice, for soft leftovers. */
  Count live() throws Exception {
    jcmd("GC.class_histogram");
    return line(jcmd("GC.class_histogram"), "Total");
  }

  String jcmd(String... command) throws Exception {
    var all = new ArrayList<>(List.of(tool("jcmd"), "" + process.pid()));
    all.addAll(List.of(command));
    var p = new ProcessBuilder(all).redirectErrorStream(true).start();
    var text = new String(p.getInputStream().readAllBytes());
    p.waitFor();
    return text;
  }

  private MBeanServerConnection beans() throws Exception {
    if (connector == null) {
      var vm = VirtualMachine.attach("" + process.pid());
      var address = vm.startLocalManagementAgent();
      vm.detach();
      connector = JMXConnectorFactory.connect(new JMXServiceURL(address));
    }
    return connector.getMBeanServerConnection();
  }

  record Counters(long allocated, long gcs, long gcMs, long cpu) {
    Counters minus(Counters o) {
      return new Counters(allocated - o.allocated, gcs - o.gcs, gcMs - o.gcMs, cpu - o.cpu);
    }
  }

  Counters counters() throws Exception {
    var beans = beans();
    long gcs = 0, ms = 0;
    for (var name : beans.queryNames(new ObjectName("java.lang:type=GarbageCollector,*"), null)) {
      if (name.toString().contains("Concurrent")) continue;
      gcs += (Long) beans.getAttribute(name, "CollectionCount");
      ms += (Long) beans.getAttribute(name, "CollectionTime");
    }
    return new Counters(
        (Long)
            beans.getAttribute(
                new ObjectName("java.lang:type=Threading"), "TotalThreadAllocatedBytes"),
        gcs,
        ms,
        (Long)
            beans.getAttribute(new ObjectName("java.lang:type=OperatingSystem"), "ProcessCpuTime"));
  }

  String option(String name) throws Exception {
    var data =
        (CompositeData)
            beans()
                .invoke(
                    new ObjectName("com.sun.management:type=HotSpotDiagnostic"),
                    "getVMOption",
                    new Object[] {name},
                    new String[] {"java.lang.String"});
    return data.get("value").toString();
  }

  /** In MB. Pages that macOS has compressed or swapped out are missing. */
  long rss() throws Exception {
    var p = new ProcessBuilder("ps", "-o", "rss=", "-p", "" + process.pid()).start();
    return Long.parseLong(new String(p.getInputStream().readAllBytes()).strip()) / 1024;
  }

  /** The value in effect in this JVM, whatever the command line said. */
  static boolean on(String flag) {
    return Boolean.parseBoolean(
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
            .getVMOption(flag)
            .getValue());
  }

  @Override
  public void close() throws Exception {
    try {
      if (connector != null) connector.close();
    } catch (java.io.IOException e) {
      /* the JVM is gone */
    }
    process.destroyForcibly().waitFor();
    all.remove(process);
    Files.deleteIfExists(log);
  }
}
