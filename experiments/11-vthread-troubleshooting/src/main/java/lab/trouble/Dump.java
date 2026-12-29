package lab.trouble;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What can be read out of a JSON thread dump. The JDK writes one property per line, so a few
 * patterns are enough.
 */
record Dump(String json, List<T> threads) {

  /**
   * waitsFor is a monitor or a park blocker, owner is only there for java.util.concurrent locks
   * that know their owner.
   */
  record T(
      long tid,
      String name,
      boolean virtual,
      String state,
      String waitsFor,
      Long owner,
      List<String> owns,
      Long carrier,
      List<String> stack,
      String json) {
    String place() {
      return stack.stream()
          .filter(f -> f.contains("lab.trouble.") && !f.contains("Faults.sleep("))
          .findFirst()
          .map(f -> f.replaceAll(".*\\.(\\w+)\\(.*", "$1"))
          .orElse("(no frame of ours)");
    }

    @Override
    public String toString() {
      return "#" + tid + " " + name;
    }
  }

  static Dump parse(String json) {
    var threads = new ArrayList<T>();
    var starts = Pattern.compile("\\{\\s*\"tid\": \"(\\d+)\"").matcher(json).results().toList();
    for (int i = 0; i < starts.size(); i++) {
      var s =
          json.substring(
                  starts.get(i).start(),
                  i + 1 < starts.size() ? starts.get(i + 1).start() : json.length())
              .replaceAll("(?s)\\n\\s*\"threadCount\".*", "");
      var owned =
          s.contains("\"monitorsOwned\"") ? s.substring(s.indexOf("\"monitorsOwned\"")) : "";
      var stack = s.contains("\"stack\": [") ? s.substring(s.indexOf("\"stack\": [") + 10) : "";
      stack = stack.substring(0, Math.max(0, stack.indexOf(']')));
      var waits = first(s, "\"(?:blockedOn|waitingOn|object)\": \"([^\"]+)\"");
      var owner = first(s, "\"owner\": \"(\\d+)\"");
      var carrier = first(s, "\"carrier\": \"(\\d+)\"");
      threads.add(
          new T(
              Long.parseLong(starts.get(i).group(1)),
              first(s, "\"name\": \"([^\"]*)\""),
              s.contains("\"virtual\": true"),
              first(s, "\"state\": \"(\\w+)\""),
              shortName(waits),
              owner == null ? null : Long.valueOf(owner),
              all(owned, "\"([\\w.$\\\\/]+@[0-9a-f]+)\"").stream().map(Dump::shortName).toList(),
              carrier == null ? null : Long.valueOf(carrier),
              all(stack, "\"([^\"]+)\""),
              s));
    }
    return new Dump(json, threads);
  }

  T named(String name) {
    return threads.stream().filter(t -> t.name.equals(name)).findFirst().orElseThrow();
  }

  /** The tool prints who waits for what, but never the word deadlock. This is the missing step. */
  String cycle() {
    var holder = new HashMap<String, Long>();
    for (var t : threads) for (var o : t.owns) holder.put(o, t.tid);
    var byId = threads.stream().collect(Collectors.toMap(T::tid, t -> t, (a, _) -> a));
    for (var start : threads) {
      var path = new ArrayList<T>();
      for (var t = start; t != null && !path.contains(t); ) {
        path.add(t);
        Long next =
            t.owner != null
                ? t.owner
                : t.waitsFor == null || "RUNNABLE".equals(t.state) ? null : holder.get(t.waitsFor);
        t = next == null || next == path.getLast().tid ? null : byId.get(next);
        if (t == start)
          return path.stream()
                  .map(x -> x + " waits for " + x.waitsFor + " held by")
                  .collect(Collectors.joining(" "))
              + " "
              + start;
      }
    }
    return "cannot be told from this dump";
  }

  Map<String, List<T>> places() {
    return threads.stream()
        .filter(t ->
            t.stack.stream().anyMatch(f -> f.contains("lab.trouble."))
                && t.name.matches("(request|early)-.*"))
        .collect(Collectors.groupingBy(T::place, TreeMap::new, Collectors.toList()));
  }

  static String shortName(String s) {
    return s == null
        ? null
        : s.replace("lab.trouble.child.", "").replace("java.util.concurrent.", "");
  }

  private static String first(String s, String regex) {
    Matcher m = Pattern.compile(regex).matcher(s);
    return m.find() ? m.group(1) : null;
  }

  private static List<String> all(String s, String regex) {
    return Pattern.compile(regex).matcher(s).results().map(r -> r.group(1)).toList();
  }
}
