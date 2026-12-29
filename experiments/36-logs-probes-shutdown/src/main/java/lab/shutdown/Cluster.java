package lab.shutdown;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Nginx and two "machines" in a Docker network of their own. A machine is a container that only
 * sleeps, the services run in it with docker exec: stopping one closes its port and nothing else.
 * Services on the host would be simpler, but Docker Desktop then sits between Nginx and the closing
 * port, and some connects hang for 60 s instead of being refused.
 */
class Cluster implements AutoCloseable {
  static final String NET = "java25-lab-net36",
      NGINX = "java25-lab-nginx36",
      A = "java25-lab-app36-a",
      B = "java25-lab-app36-b";
  static final int PORTS = 4; // services per machine: one variant each, on 8080, 8081 and so on

  final int port = Child.freePort();
  private final int[] published = new int[2 * PORTS];
  private final Thread cleaner = new Thread(this::remove);
  private int version;

  /**
   * @param http what goes into the http block, the server block has to include /lab/version
   */
  Cluster(Path jar, String http, String... mounts) throws Exception {
    for (var name : List.of(NGINX, A, B)) {
      var label = docker("inspect", "-f", "{{index .Config.Labels \"lesson\"}}", name);
      if (label.equals("0 36")) docker("rm", "-f", name); // ours, left over from a killed run
      else if (label.startsWith("0 ")) throw new IllegalStateException(name + " is not ours");
    }
    var label = docker("network", "inspect", "-f", "{{index .Labels \"lesson\"}}", NET);
    if (label.equals("0 36")) docker("network", "rm", NET);
    Runtime.getRuntime().addShutdownHook(cleaner);
    must("network", "create", "--label", "lesson=36", NET);
    for (int m = 0; m < 2; m++) {
      var args = new ArrayList<>(List.of("-v", jar + ":/app.jar:ro"));
      for (var mount : mounts) args.addAll(List.of("-v", mount));
      for (int i = 0; i < PORTS; i++) {
        published[m * PORTS + i] = Child.freePort();
        args.addAll(
            List.of("-p", "127.0.0.1:" + published[m * PORTS + i] + ":" + (Child.FIRST_PORT + i)));
      }
      args.addAll(List.of("eclipse-temurin:25-jre", "sleep", "infinity"));
      container(m == 0 ? A : B, args);
    }
    container(
        NGINX,
        List.of(
            "-p",
            "127.0.0.1:" + port + ":80",
            "nginx:stable-alpine",
            "sh",
            "-c",
            "mkdir /lab; until [ -e /lab/go ]; do sleep 0.1; done;"
                + " exec nginx -c /lab/nginx.conf -g 'daemon off;'"));
    write(http);
    must("exec", NGINX, "touch", "/lab/go");
    serving();
  }

  /** The port on this computer that leads to a service in a machine, only for the parent. */
  int published(String machine, int port) {
    return published[(machine.equals(A) ? 0 : PORTS) + port - Child.FIRST_PORT];
  }

  private static void container(String name, List<String> more) {
    var args = new ArrayList<>(List.of("run", "-d", "--pull", "never", "--label", "lesson=36"));
    args.addAll(List.of("--network", NET, "--name", name));
    args.addAll(more);
    must(args.toArray(String[]::new));
  }

  /** Returns when only the new worker answers. Requests in progress finish in the old one. */
  void reload(String http) throws Exception {
    write(http);
    must("exec", NGINX, "nginx", "-c", "/lab/nginx.conf", "-s", "reload");
    serving();
  }

  /** Through docker exec: a mounted directory can show the container half of a new file. */
  private void write(String http) {
    // one worker: every worker has its own idle connections and its own idea of who is down
    var config =
        """
        worker_processes 1;
        error_log /lab/error.log info;
        events { worker_connections 4096; }
        http {
          log_format lab '$arg_r|$request_method|$status|$upstream_addr|$upstream_status';
          access_log /lab/access.log lab;
        %s
        }
        """
            .formatted(http);
    must(
        "exec",
        NGINX,
        "sh",
        "-c",
        "printf '%s' \"$1\" > /lab/version; printf '%s' \"$2\" > /lab/nginx.conf",
        "sh",
        "location = /v { return 200 v" + ++version + "; }",
        config);
  }

  /** The old worker keeps accepting for a moment, so the new version has to be seen for 300 ms. */
  private void serving() throws InterruptedException {
    long since = System.nanoTime(), end = since + 15_000_000_000L;
    while (System.nanoTime() - since < 300_000_000) {
      if (!Http.get(port, "/v").text().equals("v" + version)) since = System.nanoTime();
      if (since > end) throw new IllegalStateException("nginx: " + docker("logs", NGINX));
      Thread.sleep(10);
    }
  }

  List<String> access() {
    return docker("exec", NGINX, "cat", "/lab/access.log").substring(2).lines().toList();
  }

  List<String> errors() {
    return docker("exec", NGINX, "cat", "/lab/error.log").substring(2).lines().toList();
  }

  private static void must(String... args) {
    var out = docker(args);
    if (!out.startsWith("0 "))
      throw new IllegalStateException("docker " + String.join(" ", args) + ": " + out);
  }

  /** Exit code, a space and the output. */
  static String docker(String... args) {
    var command = new java.util.ArrayList<>(List.of("docker"));
    command.addAll(List.of(args));
    try {
      var p = new ProcessBuilder(command).redirectErrorStream(true).start();
      var out = new String(p.getInputStream().readAllBytes()).strip();
      return p.waitFor() + " " + out;
    } catch (IOException | InterruptedException e) {
      return "-1 " + e;
    }
  }

  private void remove() {
    docker("rm", "-f", NGINX, A, B);
    docker("network", "rm", NET);
  }

  @Override
  public void close() {
    Runtime.getRuntime().removeShutdownHook(cleaner);
    remove();
  }
}
