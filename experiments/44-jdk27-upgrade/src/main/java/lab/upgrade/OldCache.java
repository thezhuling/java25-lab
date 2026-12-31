package lab.upgrade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** An AOT cache made by 25, offered to 25 and to 27. No prediction, it backs one checklist line. */
class OldCache {
  static void run() throws Exception {
    Main.title("an AOT cache made by 25");
    var directory = Files.createTempDirectory("lab-44");
    try {
      var cache = directory.resolve("app.aot");
      Child.main(Child.OLD, List.of("-XX:AOTCacheOutput=" + cache), FinalFieldChild.class, "own");
      if (!Files.exists(cache)) throw new IllegalStateException("25 made no cache");
      start("25, AOTMode=on      ", Child.OLD, cache, "-XX:AOTMode=on");
      start("27, default         ", Child.NEW, cache, "-XX:AOTMode=auto");
      start("27, AOTMode=required", Child.NEW, cache, "-XX:AOTMode=required");
      start("27, AOTMode=on      ", Child.NEW, cache, "-XX:AOTMode=on");
    } finally {
      Child.delete(directory);
    }
  }

  private static void start(String name, Path jdk, Path cache, String mode) throws Exception {
    var result =
        Child.main(jdk, List.of("-XX:AOTCache=" + cache, mode), FinalFieldChild.class, "own");
    System.out.println(
        "     "
            + name
            + " exit code "
            + result.exit()
            + ", program ran: "
            + !result.answers().isEmpty());
    result.lines().stream()
        .filter(l -> !l.startsWith("R ") && !l.startsWith("WARNING"))
        .limit(3)
        .forEach(l -> System.out.println("       " + l.replace(cache.toString(), "app.aot")));
  }
}
