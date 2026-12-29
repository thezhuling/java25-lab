package lab.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Two issuers and three server certificates, made with keytool in a temporary directory. */
class Certificates {
  private static final char[] PASSWORD = "changeit".toCharArray();
  private final Path dir;
  private final KeyStore store;

  Certificates(Path dir) throws Exception {
    this.dir = dir;
    var file = dir.resolve("all.p12");
    for (var ca : List.of("ca-1", "ca-2")) keytool(file, ca, "-ext", "bc:c");
    for (var server : List.of("server-a:ca-1", "server-b:ca-1", "server-c:ca-2")) {
      var names = server.split(":");
      keytool(file, names[0], "-signer", names[1], "-ext", "san=ip:127.0.0.1");
    }
    store = KeyStore.getInstance(file.toFile(), PASSWORD);
  }

  private static void keytool(Path store, String name, String... more) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin/keytool").toString(),
                "-genkeypair",
                "-keystore",
                store.toString(),
                "-storepass",
                new String(PASSWORD),
                "-alias",
                name,
                "-dname",
                "CN=" + name,
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-validity",
                "2"));
    command.addAll(List.of(more));
    var p = new ProcessBuilder(command).redirectErrorStream(true).start();
    var out = new String(p.getInputStream().readAllBytes());
    if (p.waitFor() != 0) throw new IllegalStateException(out);
  }

  void certificate(String name, String file) throws Exception {
    replace(file, pem("CERTIFICATE", store.getCertificate(name).getEncoded()));
  }

  void key(String name, String file) throws Exception {
    replace(file, pem("PRIVATE KEY", store.getKey(name, PASSWORD).getEncoded()));
  }

  String location(String file) {
    return "file:" + dir.resolve(file);
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + "-----\n"
        + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der)
        + "\n-----END "
        + type
        + "-----\n";
  }

  /** Never lets a reader see half a file. */
  private void replace(String file, String text) throws IOException {
    var next = dir.resolve(file + ".next");
    Files.writeString(next, text);
    Files.move(
        next,
        dir.resolve(file),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
  }
}
