package lab.http3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/// Runs on your machine and only starts two containers: Nginx, and a JDK 27 that shares its
/// network.
///
/// ```
/// bin/lesson 48-http3
/// LAB_OPTIONAL=1 bin/lesson 48-http3
/// bin/lesson 48-http3 check
/// ```
///
/// The client is not run on the Mac itself, because Docker Desktop changes the source port of a UDP
/// flow now and then. That breaks the HTTP/3 connections of this client, see part 4.
public class Main {
  static final String NGINX = "java25-lab-http3";
  static final String PASSWORD = "not-a-secret";

  public static void main(String[] args) throws Exception {
    var jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    var dir = Files.createDirectories(jar.resolveSibling("net"));
    certificate(dir);
    Files.writeString(dir.resolve("nginx.conf"), nginx());
    remove();
    int exit;
    try {
      run(
          List.of(
              "docker",
              "run",
              "-d",
              "--name",
              NGINX,
              "-v",
              dir + ":/net:ro",
              "-v",
              dir.resolve("nginx.conf") + ":/etc/nginx/nginx.conf:ro",
              "nginx:1.31.11"));
      var command =
          new ArrayList<>(
              List.of(
                  "docker",
                  "run",
                  "--rm",
                  "--network",
                  "container:" + NGINX,
                  "-v",
                  jar + ":/lab.jar:ro",
                  "-v",
                  dir + ":/net:ro"));
      if (System.getenv("LAB_OPTIONAL") != null) command.addAll(List.of("-e", "LAB_OPTIONAL=1"));
      command.addAll(
          List.of("eclipse-temurin:27-jdk", "java", "-cp", "/lab.jar", "lab.http3.Inside"));
      command.addAll(List.of(args));
      exit = new ProcessBuilder(command).inheritIO().start().waitFor();
      if (System.getenv("LAB_OPTIONAL") != null) whatNginxSaw();
    } finally {
      remove();
    }
    System.exit(exit);
  }

  /// Only part 4 changes a source port, so these lines are about that connection.
  private static void whatNginxSaw() throws Exception {
    var logs = new ProcessBuilder("docker", "logs", NGINX).redirectErrorStream(true).start();
    var lines = new String(logs.getInputStream().readAllBytes()).lines().toList();
    for (var text : List.of("quic migrated to path", "no available client ids for new path"))
      System.out.printf(
          "   Nginx logged \"%s\": %d times%n",
          text, lines.stream().filter(l -> l.contains(text)).count());
  }

  private static void remove() throws Exception {
    new ProcessBuilder("docker", "rm", "-f", NGINX)
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start()
        .waitFor();
  }

  private static void run(List<String> command) throws Exception {
    var process =
        new ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    if (process.waitFor() != 0)
      throw new IllegalStateException("failed: " + String.join(" ", command));
  }

  /// A new key for every run, valid for `localhost` only. The client trusts this certificate
  /// instead of switching the check off.
  private static void certificate(Path dir) throws Exception {
    var store = dir.resolve("key.p12");
    Files.deleteIfExists(store);
    run(
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
            "-genkeypair",
            "-alias",
            "lab",
            "-keyalg",
            "EC",
            "-groupname",
            "secp256r1",
            "-dname",
            "CN=localhost",
            "-ext",
            "SAN=dns:localhost",
            "-validity",
            "30",
            "-storetype",
            "PKCS12",
            "-keystore",
            store.toString(),
            "-storepass",
            PASSWORD));
    var keys = KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray());
    pem(dir.resolve("cert.pem"), "CERTIFICATE", keys.getCertificate("lab").getEncoded());
    pem(
        dir.resolve("key.pem"),
        "PRIVATE KEY",
        keys.getKey("lab", PASSWORD.toCharArray()).getEncoded());
  }

  private static void pem(Path file, String type, byte[] der) throws Exception {
    var body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der);
    Files.writeString(
        file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
  }

  /// TCP goes straight to Nginx. Its UDP side listens 1000 ports higher, behind a `UdpGate`.
  private static String nginx() {
    var servers = new StringBuilder();
    for (int port : Inside.PORTS) {
      var altSvc =
          port == Inside.DROP_NO_ALT_SVC
              ? ""
              : "add_header Alt-Svc 'h3=\":%d\"; ma=3600' always;".formatted(port);
      servers.append(
          """
            server {
              listen %d ssl;
              listen %d quic reuseport;
              http2 on;
              %s
              add_header X-Served-Over $server_protocol always;
              location / { return 200 "ok"; }
              location /slow { proxy_pass http://127.0.0.1:%d; }
            }
          """
              .formatted(port, port + 1000, altSvc, Inside.SLOW));
    }
    return """
    error_log stderr info;
    events {}
    http {
      access_log off;
      ssl_certificate /net/cert.pem;
      ssl_certificate_key /net/key.pem;
    %s}
    """
        .formatted(servers);
  }
}
