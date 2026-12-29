package lab.jdbc.child;

import com.mysql.cj.conf.PropertySet;
import com.mysql.cj.protocol.StandardSocketFactory;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A socket factory for the driver that remembers every command sent to MySQL, with the stack that
 * sent it.
 */
public class Wire extends StandardSocketFactory {
  static final Map<Integer, String> NAMES =
      Map.of(
          0x01,
          "COM_QUIT",
          0x02,
          "COM_INIT_DB",
          0x03,
          "COM_QUERY",
          0x0e,
          "COM_PING",
          0x16,
          "COM_STMT_PREPARE",
          0x17,
          "COM_STMT_EXECUTE",
          0x19,
          "COM_STMT_CLOSE",
          0x1a,
          "COM_STMT_RESET",
          0x1f,
          "COM_RESET_CONNECTION");

  record Command(String name, String text, List<StackTraceElement> stack) {
    @Override
    public String toString() {
      return text.isEmpty() ? name : name + " " + text;
    }
  }

  private static final List<Command> SENT = new CopyOnWriteArrayList<>();

  /** The commands since the last call. */
  static List<Command> take() {
    var all = new ArrayList<>(SENT);
    SENT.clear();
    return all;
  }

  @Override
  protected Socket createSocket(PropertySet props) {
    return new Socket() {
      @Override
      public OutputStream getOutputStream() throws IOException {
        return new FilterOutputStream(super.getOutputStream()) {
          @Override
          public void write(byte[] b, int off, int len) throws IOException {
            // The driver flushes one packet per write: 3 bytes length, 1 byte sequence number,
            // payload. A command starts with number 0.
            if (len > 4 && b[off + 3] == 0) {
              int code = b[off + 4] & 0xff;
              var text =
                  code == 0x03 || code == 0x02 || code == 0x16
                      ? new String(b, off + 5, len - 5, StandardCharsets.UTF_8)
                      : "";
              // COM_QUERY has two bytes for query attributes in front of the text
              SENT.add(
                  new Command(
                      NAMES.getOrDefault(code, "0x" + Integer.toHexString(code)),
                      text.replaceAll("^[\\x00-\\x1f]+", ""),
                      List.of(new Throwable().getStackTrace())));
            }
            out.write(b, off, len);
          }
        };
      }
    };
  }
}
