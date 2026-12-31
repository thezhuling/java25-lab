package lab.upgrade;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;

/** Reads the slow answer once as a string and once as a stream. */
class TimeoutChild {
  interface Read {
    int length() throws Exception;
  }

  public static void main(String[] args) throws Exception {
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      var request =
          HttpRequest.newBuilder(URI.create(args[0])).timeout(Duration.ofSeconds(1)).build();
      timed("ofString     ", () -> client.send(request, BodyHandlers.ofString()).body().length());
      timed(
          "ofInputStream",
          () -> {
            var response = client.send(request, BodyHandlers.ofInputStream());
            try (var body = response.body()) {
              return body.readAllBytes().length;
            }
          });
    }
  }

  private static void timed(String what, Read read) throws Exception {
    long start = System.nanoTime();
    String result;
    try {
      result = "all " + read.length() + " bytes";
    } catch (IOException e) {
      result = e + (e.getCause() == null ? "" : ", cause " + e.getCause());
    }
    System.out.printf(
        "R on %s %s after %4d ms: %s%n",
        Runtime.version().feature(), what, (System.nanoTime() - start) / 1_000_000, result);
  }
}
