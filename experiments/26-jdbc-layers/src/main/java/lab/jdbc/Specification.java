package lab.jdbc;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * P1: one program reads the java.sql module of both JDKs, so the two sides are printed by the same
 * rules.
 */
class Specification {
  // strictfp is left out: javac stopped writing the flag in JDK 17
  static final int FLAGS =
      Modifier.PUBLIC
          | Modifier.PROTECTED
          | Modifier.STATIC
          | Modifier.FINAL
          | Modifier.ABSTRACT
          | Modifier.INTERFACE;

  static final List<String>
      JDBC = List.of("/modules/java.sql/java/sql", "/modules/java.sql/javax/sql"),
      HTTP = List.of("/modules/java.net.http/java/net/http");

  static void compare(Path java11) throws Exception {
    TreeSet<String> old, current, http;
    try (FileSystem jrt =
        FileSystems.newFileSystem(URI.create("jrt:/"), Map.of("java.home", java11.toString()))) {
      old = api(jrt, JDBC);
      http = api(jrt, HTTP);
    }
    var jrt25 = FileSystems.getFileSystem(URI.create("jrt:/"));
    current = api(jrt25, JDBC);
    var gone = new TreeSet<>(old);
    gone.removeAll(current);
    var added = new TreeSet<>(current);
    added.removeAll(old);
    System.out.println(
        "P1  java.sql and javax.sql, public and protected API: "
            + summary(old)
            + " in JDK 11, "
            + summary(current)
            + " in JDK "
            + Runtime.version().feature());
    System.out.println(
        "P1  only in 11: "
            + gone.size()
            + ", only in "
            + Runtime.version().feature()
            + ": "
            + added.size());
    gone.forEach(l -> System.out.println("      - " + l));
    added.forEach(l -> System.out.println("      + " + l));
    var newer = api(jrt25, HTTP);
    newer.removeAll(http);
    System.out.println(
        "-   to show that the comparison can find something, java.net.http: "
            + newer.size()
            + " lines are new or changed");
  }

  static String summary(TreeSet<String> api) {
    return api.stream().filter(l -> l.startsWith("type ")).count()
        + " types and "
        + api.stream().filter(l -> l.startsWith("member ")).count()
        + " members";
  }

  static TreeSet<String> api(FileSystem jrt, List<String> dirs) throws Exception {
    var out = new TreeSet<String>();
    for (var dir : dirs) {
      List<Path> files;
      try (var s = Files.list(jrt.getPath(dir))) {
        files = s.filter(p -> p.toString().endsWith(".class")).toList();
      }
      for (var file : files) {
        var c = ClassFile.of().parse(Files.readAllBytes(file));
        if (!c.flags().has(AccessFlag.PUBLIC)) continue;
        var name = c.thisClass().asInternalName();
        out.add(
            "type "
                + name
                + " "
                + Modifier.toString(c.flags().flagsMask() & FLAGS)
                + " extends "
                + c.superclass().map(s -> s.asInternalName()).orElse("-")
                + " implements "
                + c.interfaces().stream().map(i -> i.asInternalName()).toList()
                + c.findAttribute(Attributes.runtimeVisibleAnnotations())
                    .map(a -> " " + a.annotations())
                    .orElse(""));
        for (var m : c.methods())
          if ((m.flags().flagsMask() & (Modifier.PUBLIC | Modifier.PROTECTED)) != 0)
            out.add(
                "member "
                    + name
                    + "."
                    + m.methodName()
                    + m.findAttribute(Attributes.signature())
                        .map(s -> s.signature().stringValue())
                        .orElse(m.methodType().stringValue())
                    + " "
                    + Modifier.toString(m.flags().flagsMask() & FLAGS)
                    + m.findAttribute(Attributes.exceptions())
                        .map(e ->
                            " throws "
                                + e.exceptions().stream()
                                    .map(x -> x.asInternalName())
                                    .sorted()
                                    .collect(Collectors.joining(",")))
                        .orElse("")
                    + m.findAttribute(Attributes.runtimeVisibleAnnotations())
                        .map(a -> " " + a.annotations())
                        .orElse(""));
        for (var f : c.fields())
          if ((f.flags().flagsMask() & (Modifier.PUBLIC | Modifier.PROTECTED)) != 0)
            out.add(
                "member "
                    + name
                    + "."
                    + f.fieldName()
                    + " "
                    + f.fieldType()
                    + " "
                    + Modifier.toString(f.flags().flagsMask() & FLAGS)
                    + f.findAttribute(Attributes.constantValue())
                        .map(v -> " = " + v.constant().constantValue())
                        .orElse("")
                    + f.findAttribute(Attributes.runtimeVisibleAnnotations())
                        .map(a -> " " + a.annotations())
                        .orElse(""));
      }
    }
    return out;
  }
}
