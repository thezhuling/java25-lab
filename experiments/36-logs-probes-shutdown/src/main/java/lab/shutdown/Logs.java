package lab.shutdown;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The same error in the ordinary format and in the three JSON formats of Boot. */
class Logs {
  static void run() throws Exception {
    System.out.println("== 2a. Structured logs ==");
    var children = new TreeMap<String, Child>();
    try {
      for (var format : List.of("plain", "ecs", "gelf", "logstash"))
        children.put(
            format,
            format.equals("plain")
                ? Child.app(Child.freePort())
                : Child.app(
                    Child.freePort(),
                    "--logging.structured.format.console=" + format,
                    "--spring.application.name=quotes"));
      for (var format : List.of("plain", "ecs", "logstash", "gelf"))
        show(format, children.get(format));
    } finally {
      for (var c : children.values()) c.close();
    }
    System.out.println();
  }

  static void show(String format, Child c) throws Exception {
    c.ready();
    int from = c.out.size();
    Http.get(c.port, "/boom");
    var lines = after(c, from);
    System.out.printf("P9 %-8s one error with a stack trace is %d lines%n", format, lines.size());
    if (format.equals("plain")) {
      for (var l : lines.subList(0, 3)) System.out.println("      " + cut(l));
    } else {
      var json = JsonMapper.shared().readTree(lines.getFirst());
      var fields = new ArrayList<String>();
      fields(json, "", fields);
      for (var f : fields) System.out.println("      " + cut(f));
    }
    from = c.out.size();
    int errors = c.err.size();
    Http.get(c.port, "/twice");
    lines = after(c, from);
    System.out.printf(
        "P9 %-8s the same key in the MDC and as a pair: %s%n",
        format, lines.isEmpty() ? "no line at all" : cut(lines.getFirst()));
    if (c.err.size() > errors) System.out.println("      stderr: " + cut(c.err.get(errors).text()));
  }

  /** What was logged since, without the lines the parent asks for. */
  static List<String> after(Child c, int from) throws InterruptedException {
    Thread.sleep(300);
    return c.out.subList(from, c.out.size()).stream().map(Child.Line::text).toList();
  }

  static void fields(JsonNode node, String path, List<String> to) {
    for (var e : node.properties())
      if (e.getValue().isObject()) fields(e.getValue(), path + e.getKey() + " > ", to);
      else to.add(path + e.getKey() + " = " + e.getValue());
  }

  static String cut(String s) {
    return s.length() <= 230 ? s : s.substring(0, 230) + "...";
  }
}
