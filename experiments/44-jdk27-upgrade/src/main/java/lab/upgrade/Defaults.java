package lab.upgrade;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/** Experiment 2, second part: what the JVM chooses when nobody says anything. */
class Defaults {
  /** Value and where it comes from, for example "true ergonomic". */
  static TreeMap<String, String> flags(Path jdk, String... more) throws Exception {
    var arguments = new ArrayList<>(List.of(more));
    arguments.addAll(List.of("-XX:+PrintFlagsFinal", "-version"));
    var flags = new TreeMap<String, String>();
    for (var line : Child.java(jdk, arguments).lines()) {
      // "     bool UseG1GC   = true    {product} {ergonomic}"
      var parts = line.strip().split("\\s+=\\s*", 2);
      if (parts.length != 2 || !parts[1].contains("{")) continue;
      var name = parts[0].substring(parts[0].lastIndexOf(' ') + 1);
      var value = parts[1].substring(0, parts[1].indexOf('{')).strip();
      var origin = parts[1].substring(parts[1].lastIndexOf('{') + 1).replace("}", "").strip();
      flags.put(name, value + " (" + origin + ")");
    }
    return flags;
  }

  static void run() throws Exception {
    Main.title("defaults, from -XX:+PrintFlagsFinal");
    for (var options : List.of(new String[] {"-XX:ActiveProcessorCount=1"}, new String[0])) {
      var old = flags(Child.OLD, options);
      var now = flags(Child.NEW, options);
      System.out.println(options.length == 1 ? options[0] : "all processors of this machine");
      for (var name : List.of("UseSerialGC", "UseG1GC", "UseCompactObjectHeaders"))
        System.out.printf("P9   %-24s 25: %-20s 27: %s%n", name, old.get(name), now.get(name));
      if (options.length == 1) continue;
      var gone = new TreeSet<>(old.keySet());
      gone.removeAll(now.keySet());
      System.out.println("     other values:");
      for (var name : old.keySet())
        if (now.containsKey(name) && !value(old.get(name)).equals(value(now.get(name))))
          System.out.println(
              "       " + name + ": " + value(old.get(name)) + " -> " + value(now.get(name)));
      var refused = new ArrayList<String>();
      var ignored = new ArrayList<String>();
      for (var name : gone) {
        var value = value(old.get(name));
        var option =
            value.matches("true|false")
                ? "-XX:" + (value.equals("true") ? "+" : "-") + name
                : "-XX:" + name + "=" + value;
        var result = Child.java(Child.NEW, List.of(option, "-version"));
        if (result.exit() == 0) ignored.add(name);
        else if (!result.containing("Unrecognized VM option").isEmpty()) refused.add(name);
        else throw new IllegalStateException(option + ": " + result.lines());
        if (name.equals("ParallelRefProcEnabled"))
          System.out.println("     example: " + option + ": " + result.lines().get(0));
      }
      System.out.println("     options of 25 that 27 only warns about: " + ignored);
      System.out.println("     options of 25 that stop 27 from starting: " + refused);
    }
  }

  private static String value(String flag) {
    return flag.replaceAll(" \\(.*", "");
  }
}
