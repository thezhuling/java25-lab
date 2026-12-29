package lab.headers;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The agent: asks this JVM for real sizes and real field offsets, and does the sum by hand. */
public class Sizes {
  static Instrumentation jvm;
  private static Object unsafe;
  private static Method offset, allocate;

  public static void premain(String args, Instrumentation i) throws Exception {
    jvm = i;
    // the public Unsafe refuses records, so open the internal one to this class
    i.redefineModule(
        Object.class.getModule(),
        Set.of(),
        Map.of("jdk.internal.misc", Set.of(Sizes.class.getModule())),
        Map.of(),
        Set.of(),
        Map.of());
    var type = Class.forName("jdk.internal.misc.Unsafe");
    unsafe = type.getMethod("getUnsafe").invoke(null);
    offset = type.getMethod("objectFieldOffset", Field.class);
    allocate = type.getMethod("allocateInstance", Class.class);
  }

  static Object create(Class<?> c) throws Exception {
    return allocate.invoke(unsafe, c); // without running a constructor
  }

  static long size(Object o) {
    return jvm.getObjectSize(o);
  }

  static List<Field> fields(Class<?> c) {
    var all = new ArrayList<Field>();
    for (; c != null; c = c.getSuperclass())
      for (var f : c.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) all.add(f);
    return all;
  }

  static int width(Class<?> type, int reference) {
    return switch (type.getName()) {
      case "long", "double" -> 8;
      case "int", "float" -> 4;
      case "short", "char" -> 2;
      case "byte", "boolean" -> 1;
      default -> reference;
    };
  }

  static int fieldBytes(Class<?> c, int reference) {
    return fields(c).stream().mapToInt(f -> width(f.getType(), reference)).sum();
  }

  /** Header, fields, padding. Fields of 8 bytes start at a multiple of 8, small ones fill gaps. */
  static long byHand(Class<?> c, int header, int reference) {
    long small = 0, big = 0;
    for (var f : fields(c)) {
      int w = width(f.getType(), reference);
      if (w == 8) big += 8;
      else small += w;
    }
    if (big == 0) return pad(header + small);
    long start = pad(header);
    return pad(start + big + Math.max(0, small - (start - header)));
  }

  /** The length follows the header; long, double and uncompressed references start at 16. */
  static long arrayByHand(Class<?> element, int length, int header, int reference) {
    int w = width(element, reference);
    return pad((w == 8 ? 16 : header + 4) + (long) w * length);
  }

  static long pad(long bytes) {
    return (bytes + 7) / 8 * 8;
  }

  static String layout(Class<?> c) throws Exception {
    record At(long offset, String name, int width) {}
    int reference = jvm.getObjectSize(new Object[2]) > 24 ? 8 : 4;
    var all = new ArrayList<At>();
    for (var f : fields(c))
      all.add(new At((long) offset.invoke(unsafe, f), f.getName(), width(f.getType(), reference)));
    all.sort(Comparator.comparingLong(At::offset));
    long next = Jvm.on("UseCompactObjectHeaders") ? 8 : 12;
    var text = new StringBuilder("0 header");
    for (var a : all) {
      if (a.offset > next) text.append(" | ").append(next).append(" GAP ").append(a.offset - next);
      text.append(" | ").append(a.offset).append(' ').append(a.name);
      next = a.offset + a.width;
    }
    long end = size(create(c));
    if (end > next) text.append(" | ").append(next).append(" PADDING ").append(end - next);
    return text + " | = " + end;
  }
}
