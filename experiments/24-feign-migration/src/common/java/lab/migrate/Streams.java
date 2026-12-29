package lab.migrate;

import java.io.IOException;
import java.io.InputStream;

class Streams {
  /** Keeps an unclosed stream from being garbage collected. */
  static volatile Object held;

  /** The server sends five parts, 100 ms apart. */
  static String read(InputStream body) throws IOException {
    body.read();
    long first = System.nanoTime();
    int rest = body.readAllBytes().length;
    boolean streamed = System.nanoTime() - first > 200_000_000L;
    return (streamed
            ? "first byte while the server was still sending"
            : "first byte only after everything had arrived")
        + ", "
        + (rest + 1)
        + " bytes";
  }

  private Streams() {}
}
