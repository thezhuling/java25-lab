package lab.grpc;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

/** The HTTP suppliers of the repository in a child process, on a free port. */
class MockHttp implements AutoCloseable {
  final String url;
  private final Process process;
  private final HttpClient http = HttpClient.newHttpClient();

  MockHttp() throws Exception {
    // MockSupplier takes a port but does not report the one it got for 0.
    int port;
    try (var free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = free.getLocalPort();
    }
    url = "http://127.0.0.1:" + port;
    var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    process =
        new ProcessBuilder(java, source().toString(), String.valueOf(port))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
    for (int i = 0; i < 100; i++) {
      if (!process.isAlive()) break;
      try {
        if (new String(get("/health")).equals("ok")) return;
      } catch (IOException e) {
        // not listening yet
      }
      Thread.sleep(100);
    }
    process.destroy();
    throw new IllegalStateException("the mock supplier did not start on " + url);
  }

  byte[] get(String path) throws Exception {
    return http.send(
            HttpRequest.newBuilder(URI.create(url + path)).build(),
            HttpResponse.BodyHandlers.ofByteArray())
        .body();
  }

  /** Up from target/grpc.jar until the repository root. */
  private static Path source() throws Exception {
    var jar = Path.of(GrpcLab.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    for (var dir = jar.getParent(); dir != null; dir = dir.getParent()) {
      var file = dir.resolve("mock-supplier/MockSupplier.java");
      if (Files.exists(file)) return file;
    }
    throw new IllegalStateException("mock-supplier/MockSupplier.java not found above " + jar);
  }

  @Override
  public void close() {
    process.destroy();
  }
}
