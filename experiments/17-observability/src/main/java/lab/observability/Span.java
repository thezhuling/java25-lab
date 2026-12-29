package lab.observability;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** A span as the query API of the backend returns it, times in microseconds. */
record Span(
    String trace,
    String id,
    String parent,
    String name,
    int kind,
    long start,
    long end,
    Map<String, String> tags) {
  static final int SERVER = 2, CLIENT = 3;

  static final List<String> SQL = List.of("query", "result-set", "generated-keys");

  static List<Span> parse(JsonNode answer) {
    var spans = new ArrayList<Span>();
    for (JsonNode s : answer.findValues("spans").stream().flatMap(JsonNode::valueStream).toList()) {
      var tags = new LinkedHashMap<String, String>();
      for (JsonNode a : s.path("attributes"))
        tags.put(a.path("key").asString(), text(a.path("value")));
      spans.add(
          new Span(
              s.path("traceId").asString(),
              s.path("spanId").asString(),
              s.path("parentSpanId").asString(""),
              s.path("name").asString(),
              s.path("kind").asInt(0),
              s.path("startTimeUnixNano").asLong() / 1000,
              s.path("endTimeUnixNano").asLong() / 1000,
              tags));
    }
    spans.sort(Comparator.comparingLong(Span::start));
    return spans;
  }

  private static String text(JsonNode value) {
    var v = value.iterator().next(); // {"stringValue": ...}, arrays are nested objects
    return v.isValueNode() ? v.asString() : v.toString();
  }

  long duration() {
    return end - start;
  }

  List<Span> children(List<Span> all) {
    return all.stream().filter(s -> s.parent.equals(id)).toList();
  }

  boolean isRoot(List<Span> all) {
    return all.stream().noneMatch(s -> s.id.equals(parent));
  }

  /**
   * Duration minus the time covered by children. Children overlap when they run in parallel, so
   * their durations must not be added up.
   */
  long self(List<Span> all) {
    long covered = 0, until = start;
    // The span "connection" is the time the connection was held. The statements in it are its
    // siblings, not its children.
    var inside =
        name.equals("connection")
            ? all.stream().filter(s -> s.parent.equals(parent) && SQL.contains(s.name)).toList()
            : children(all);
    for (Span c : inside) { // sorted by start
      long from = Math.max(until, c.start), to = Math.min(end, c.end);
      if (to > from) {
        covered += to - from;
        until = to;
      }
    }
    return duration() - covered;
  }

  String detail() {
    for (var key : List.of("http.url", "db.query.text", "jdbc.query[0]", "uri", "http.route")) {
      var v = tags.get(key);
      if (v != null)
        return v.replaceFirst("^https?://[^/]+", "").replaceFirst("\\?.*from=", "?from=");
    }
    return "";
  }

  static Span slowest(List<Span> all) {
    return all.stream().max(Comparator.comparingLong(s -> s.self(all))).orElseThrow();
  }

  static void waterfall(List<Span> all) {
    long zero = all.stream().mapToLong(Span::start).min().orElse(0),
        total = all.stream().mapToLong(Span::end).max().orElse(0) - zero;
    System.out.printf("       %8s %8s %8s  %-42s %s%n", "start", "ms", "self ms", "", "span");
    all.stream().filter(s -> s.isRoot(all)).forEach(s -> s.print(all, zero, Math.max(total, 1), 0));
  }

  private void print(List<Span> all, long zero, long total, int depth) {
    int width = 40,
        from = (int) ((start - zero) * width / total),
        length = Math.max(1, (int) (duration() * width / total));
    var bar =
        " ".repeat(Math.min(from, width - 1))
            + "#".repeat(Math.min(length, width - Math.min(from, width - 1)));
    System.out.printf(
        "       %8.1f %8.1f %8.1f  |%-40s| %s%s  %s%n",
        (start - zero) / 1e3,
        duration() / 1e3,
        self(all) / 1e3,
        bar,
        "  ".repeat(depth),
        name,
        shorten(detail()));
    children(all).forEach(c -> c.print(all, zero, total, depth + 1));
  }

  private static String shorten(String s) {
    return s.length() > 60 ? s.substring(0, 60) + "..." : s;
  }
}
