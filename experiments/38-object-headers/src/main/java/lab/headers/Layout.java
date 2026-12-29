package lab.headers;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Supplier;

/** Child JVM: what objects really cost in here. */
class Layout {
  static final int N = 100_000;
  static final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();

  static void run(String[] args) throws Exception {
    for (var part : args)
      switch (part) {
        case "flags" -> System.out.println("R flags=" + flags());
        case "sizes" -> sizes();
        case "offsets" -> offsets();
        case "all" -> all();
        case "states" -> states();
        case "rows" -> rows();
        default -> throw new IllegalArgumentException(part);
      }
  }

  static String flags() {
    var on = new ArrayList<String>();
    for (var flag :
        List.of(
            "UseCompactObjectHeaders",
            "UseObjectMonitorTable",
            "UseCompressedClassPointers",
            "UseCompressedOops")) on.add(flag + ":" + Jvm.on(flag));
    return String.join(",", on);
  }

  /** Three measurements per shape: getObjectSize, the class histogram, and allocated bytes. */
  static void sizes() throws Exception {
    int header = Jvm.on("UseCompactObjectHeaders") ? 8 : 12;
    int reference = Jvm.on("UseCompressedOops") ? 4 : 8;
    for (var c :
        List.of(
            Object.class,
            Integer.class,
            Long.class,
            String.class,
            Optional.class,
            ArrayList.class,
            Class.forName("java.util.HashMap$Node"),
            BigDecimal.class,
            LocalDateTime.class,
            Date.class,
            Shapes.OneInt.class,
            Shapes.TwoInts.class,
            Shapes.Parent.class,
            Shapes.Child.class,
            Shapes.Flags.class,
            Shapes.Offer.class,
            Shapes.Quote.class,
            Shapes.QuoteQuery.class,
            Shapes.QuoteRow.class,
            Shapes.OfferRow.class))
      print(
          c.getName().replaceAll(".*[.$]", ""),
          Sizes.fieldBytes(c, reference),
          Sizes.byHand(c, header, reference),
          c.getName(),
          () -> {
            try {
              return Sizes.create(c);
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
    for (int n : new int[] {0, 1, 4, 5, 8, 20_000}) array(byte.class, n, header, reference);
    for (int n : new int[] {1, 2, 3}) array(int.class, n, header, reference);
    for (int n : new int[] {1, 2}) array(long.class, n, header, reference);
    for (int n : new int[] {1, 2}) array(Object.class, n, header, reference);
  }

  static void array(Class<?> element, int length, int header, int reference) throws Exception {
    print(
        element.getSimpleName() + "[" + length + "]",
        Sizes.width(element, reference) * length,
        Sizes.arrayByHand(element, length, header, reference),
        element.arrayType().getName(),
        () -> Array.newInstance(element, length));
  }

  static void print(String name, int data, long byHand, String histogram, Supplier<Object> maker)
      throws Exception {
    int n = byHand > 1000 ? 1000 : N;
    var keep = new Object[n];
    for (int i = 0; i < 20_000; i++) keep[i % n] = maker.get(); // the first calls allocate more
    java.util.Arrays.fill(keep, null);
    var before = Jvm.histogram(histogram);
    long allocated = threads.getCurrentThreadAllocatedBytes();
    for (int i = 0; i < n; i++) keep[i] = maker.get();
    allocated = threads.getCurrentThreadAllocatedBytes() - allocated;
    var after = Jvm.histogram(histogram);
    System.out.printf(
        "R name=%s data=%d hand=%d size=%d histogram=%d allocated=%d%n",
        name,
        data,
        byHand,
        Sizes.size(keep[0]),
        Math.round((after.bytes() - before.bytes()) / (double) (after.count() - before.count())),
        Math.round(allocated / (double) n));
  }

  static void offsets() throws Exception {
    for (var c :
        List.of(
            Long.class,
            String.class,
            Class.forName("java.util.HashMap$Node"),
            Shapes.Child.class,
            Shapes.Flags.class))
      System.out.println(
          "R name=" + c.getSimpleName() + " layout=" + Sizes.layout(c).replace(' ', '_'));
  }

  /** The rule against every class this JVM has loaded so far, not only the hand-picked ones. */
  static void all() {
    int header = Jvm.on("UseCompactObjectHeaders") ? 8 : 12;
    int reference = Jvm.on("UseCompressedOops") ? 4 : 8;
    int seen = 0;
    var wrong = new TreeSet<String>();
    var sizes = new StringBuilder();
    for (var c : Sizes.jvm.getAllLoadedClasses()) {
      if (c.isArray()
          || c.isInterface()
          || c.isPrimitive()
          || c.isHidden()
          || c == Class.class
          || java.lang.reflect.Modifier.isAbstract(c.getModifiers())) continue;
      try {
        long real = Sizes.size(Sizes.create(c));
        seen++;
        if (real != Sizes.byHand(c, header, reference)) wrong.add(c.getName());
        sizes.append(c.getName()).append(':').append(real).append(',');
      } catch (Exception e) {
        /* cannot be created this way */
      }
    }
    System.out.println(
        "R seen=" + seen + " wrong=" + wrong.size() + " names=" + String.join(",", wrong));
    System.out.println("R classes=" + sizes);
  }

  /** The header also holds the hash code and the lock state. Does using them cost space? */
  static void states() throws Exception {
    var o = new Object();
    long fresh = Sizes.size(o);
    System.identityHashCode(o);
    long hashed = Sizes.size(o), locked, inflated;
    synchronized (o) {
      locked = Sizes.size(o);
      o.wait(1); // waiting needs a full monitor
      inflated = Sizes.size(o);
    }
    System.out.printf(
        "R fresh=%d hashed=%d locked=%d inflated=%d%n", fresh, hashed, locked, inflated);
  }

  enum Cabin {
    ECONOMY,
    BUSINESS
  }

  record Text(long flight, int price, String cabin) {}

  record Coded(long flight, int price, Cabin cabin) {}

  /** The same rows in three shapes. */
  static void rows() throws Exception {
    int n = Main.SMALL ? 200_000 : 1_000_000;
    System.out.printf(
        "R text=%.1f",
        perRow(
            n,
            () -> {
              var rows = new Text[n];
              // every parsed row brings its own String
              for (int i = 0; i < n; i++)
                rows[i] = new Text(i, i, new String("ECONOMY".toCharArray()));
              return rows;
            }));
    System.out.printf(
        " enum=%.1f",
        perRow(
            n,
            () -> {
              var rows = new Coded[n];
              for (int i = 0; i < n; i++) rows[i] = new Coded(i, i, Cabin.ECONOMY);
              return rows;
            }));
    System.out.printf(
        " arrays=%.1f%n", perRow(n, () -> new Object[] {new long[n], new int[n], new byte[n]}));
  }

  static double perRow(int n, Supplier<Object> data) throws Exception {
    long before = Jvm.histogram("Total").bytes();
    var keep = data.get();
    long after = Jvm.histogram("Total").bytes();
    java.lang.ref.Reference.reachabilityFence(keep);
    return (after - before) / (double) n;
  }
}
