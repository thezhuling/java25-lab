package lab.ecosystem;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** One command per line on stdin, one answer "R ..." on stdout; everything else is the log. */
class Commands {
  interface Handler {
    Object handle(String command, String argument) throws Exception;
  }

  static void serve(Handler handler) throws Exception {
    var in = new BufferedReader(new InputStreamReader(System.in));
    for (String line; (line = in.readLine()) != null; ) {
      var parts = line.split(" ", 2);
      Object answer;
      try {
        answer = handler.handle(parts[0], parts.length > 1 ? parts[1] : "");
      } catch (Throwable e) {
        answer = "threw " + Report.reason(e);
      }
      answer(String.valueOf(answer));
    }
  }

  static void answer(String text) {
    System.out.println("R " + Report.oneLine(text));
  }
}
