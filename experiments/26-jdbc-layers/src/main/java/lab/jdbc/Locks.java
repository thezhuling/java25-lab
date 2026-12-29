package lab.jdbc;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.reflect.AccessFlag;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;

/** P2, P3: count the locks in the bytecode of the drivers and pools. */
class Locks {
  record Count(int methods, int blocks, int locks) {
    int monitors() {
      return methods + blocks;
    }
  }

  static void count() throws Exception {
    System.out.println(
        "P2  jar              synchronized methods  monitorenter  calls of Lock.lock()");
    for (var v : Main.DRIVERS) row("driver " + v, count(classes("driver-" + v)));
    System.out.println("P2  how the driver guards one query:");
    for (var v : Main.DRIVERS) {
      var driver = classes("driver-" + v);
      System.out.printf(
          "      %-8s StatementImpl.executeQuery: %-22s ReadAheadInputStream.read: %s%n",
          v,
          guards(driver.get("com/mysql/cj/jdbc/StatementImpl"), "executeQuery"),
          guards(driver.get("com/mysql/cj/protocol/ReadAheadInputStream"), "read"));
    }
    System.out.println("P2  what is left in 26.10.0, methods + blocks per class:");
    var left = new TreeMap<String, Integer>();
    classes("driver-26.10.0")
        .forEach((name, c) -> {
          int n = count(Map.of(name, c)).monitors();
          if (n > 0) left.put(name.replaceFirst("com/mysql/cj/", ""), n);
        });
    System.out.println("      " + left);
    System.out.println("-   for comparison, the pool:");
    for (var v : List.of("4.0.3", "7.1.0")) row("HikariCP " + v, count(classes("pool-" + v)));

    System.out.println(
        "P3  driver    manifest   getJDBCMajorVersion.getJDBCMinorVersion   java.sql interfaces of"
            + " ConnectionImpl, ClientPreparedStatement, ResultSetImpl");
    for (var v : Main.DRIVERS) {
      var driver = classes("driver-" + v);
      var meta = driver.get("com/mysql/cj/jdbc/DatabaseMetaData");
      var interfaces = new TreeSet<String>();
      for (var c : List.of("ConnectionImpl", "ClientPreparedStatement", "result/ResultSetImpl"))
        jdbc(driver, "com/mysql/cj/jdbc/" + c, interfaces);
      try (var jar = new JarFile(Main.jar("driver-" + v).toFile())) {
        System.out.printf(
            "P3  %-9s JDBC %s   %s.%s   %s%n",
            v,
            jar.getManifest().getMainAttributes().getValue("Specification-Version"),
            constant(meta, "getJDBCMajorVersion"),
            constant(meta, "getJDBCMinorVersion"),
            interfaces);
      }
    }
  }

  static void row(String name, Count c) {
    System.out.printf("P2  %-16s %20d %13d %22d%n", name, c.methods, c.blocks, c.locks);
  }

  static Count count(Map<String, ClassModel> classes) {
    int methods = 0, blocks = 0, locks = 0;
    for (var c : classes.values())
      for (var m : c.methods()) {
        if (m.flags().has(AccessFlag.SYNCHRONIZED)) methods++;
        if (m.code().isEmpty()) continue;
        for (var e : m.code().get()) {
          if (e instanceof MonitorInstruction i && i.opcode() == Opcode.MONITORENTER) blocks++;
          if (isLock(e)) locks++;
        }
      }
    return new Count(methods, blocks, locks);
  }

  static boolean isLock(Object e) {
    return e instanceof InvokeInstruction i
        && i.name().equalsString("lock")
        && i.owner().asInternalName().startsWith("java/util/concurrent/locks/");
  }

  /** The guards of all overloads with a body, or "none". */
  static String guards(ClassModel c, String method) {
    var found = new TreeSet<String>();
    for (MethodModel m : c.methods())
      if (m.methodName().equalsString(method) && !m.flags().has(AccessFlag.BRIDGE)) {
        if (m.flags().has(AccessFlag.SYNCHRONIZED)) found.add("synchronized method");
        m.code()
            .ifPresent(code ->
                code.forEach(e -> {
                  if (e instanceof MonitorInstruction) found.add("synchronized block");
                  if (isLock(e))
                    found.add(
                        ((InvokeInstruction) e).owner().asInternalName().replaceFirst(".*/", "")
                            + ".lock()");
                }));
      }
    return found.isEmpty() ? "none" : String.join(", ", found);
  }

  static Object constant(ClassModel c, String method) {
    for (var m : c.methods())
      if (m.methodName().equalsString(method))
        for (var e : m.code().orElseThrow())
          if (e instanceof ConstantInstruction i) return i.constantValue();
    return "?";
  }

  static void jdbc(Map<String, ClassModel> driver, String name, TreeSet<String> out) {
    if (name.startsWith("java/sql/")) out.add(name.substring("java/sql/".length()));
    var c = driver.get(name);
    if (c == null) return;
    c.superclass().ifPresent(s -> jdbc(driver, s.asInternalName(), out));
    c.interfaces().forEach(i -> jdbc(driver, i.asInternalName(), out));
  }

  static Map<String, ClassModel> classes(String name) throws Exception {
    var out = new TreeMap<String, ClassModel>();
    try (var jar = new JarFile(Main.jar(name).toFile())) {
      for (var e :
          jar.stream()
              .filter(e ->
                  e.getName().endsWith(".class")
                      && !e.getName().startsWith("META-INF/")
                      && !e.getName().endsWith("module-info.class"))
              .toList())
        try (var in = jar.getInputStream(e)) {
          var c = ClassFile.of().parse(in.readAllBytes());
          out.put(c.thisClass().asInternalName(), c);
        }
    }
    return out;
  }
}
