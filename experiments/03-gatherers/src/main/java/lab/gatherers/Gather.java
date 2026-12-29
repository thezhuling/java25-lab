package lab.gatherers;

import static java.util.stream.Collectors.collectingAndThen;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toMap;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Gatherers and four smaller features. Lines without a P number were added after the predictions.
 * Run with bin/lesson 03-gatherers.
 */
public class Gather {
  static final int MANY = 1000, ROUNDS = 200;
  static final AtomicInteger pulled = new AtomicInteger();

  /** Counts what is really taken from upstream. */
  static Stream<Offer> offers(int n) {
    pulled.set(0);
    return IntStream.range(0, n)
        .mapToObj(i -> {
          pulled.incrementAndGet();
          return Offer.nth(i);
        });
  }

  public static void main(String[] args) throws Exception {
    batches();
    lazy();
    distinct();
    shortCircuitMistakes();
    parallel();
    sequenced();
    constructors();
    unnamed();
    versions();
  }

  static void batches() {
    section("1 batches of three");
    show(
        "P1 8 offers, windowFixed(3): sizes",
        () -> offers(8).gather(Gatherers.windowFixed(3)).map(List::size).toList());
    show(
        "P1 same content as toList + subList loop",
        () ->
            offers(8)
                .gather(Gatherers.windowFixed(3))
                .toList()
                .equals(Loops.batches(offers(8), 3)));
    show(
        "P1 empty stream: number of batches",
        () -> offers(0).gather(Gatherers.windowFixed(3)).count());
    show(
        "P1 change a batch of windowFixed",
        () -> offers(8).gather(Gatherers.windowFixed(3)).toList().getFirst().set(0, null));
    var all = new ArrayList<>(List.of("a", "b", "c", "d"));
    show(
        "P1 change a batch made by subList of an ArrayList, whole list",
        () -> {
          all.subList(0, 3).set(0, "CHANGED");
          return all;
        });
    show(
        "P1 change a batch made by subList of toList(), as in the loop",
        () -> Loops.batches(offers(8), 3).getFirst().set(0, null));
    show(
        "   windowFixed(Integer.MAX_VALUE) on one offer",
        () -> offers(1).gather(Gatherers.windowFixed(Integer.MAX_VALUE)).toList());
  }

  static void lazy() {
    section("2 only the first 2 batches of 10, from " + MANY + " offers");
    show(
        "P2 windowFixed + limit: pulled",
        () -> {
          offers(MANY).gather(Gatherers.windowFixed(10)).limit(2).toList();
          return pulled;
        });
    show(
        "P2 collect, then loop: pulled",
        () -> {
          Loops.batches(offers(MANY), 10).subList(0, 2);
          return pulled;
        });
    show(
        "   loop over an iterator: pulled",
        () -> {
          Loops.firstBatches(offers(MANY), 10, 2);
          return pulled;
        });
    show(
        "P2 sorted + windowFixed + limit: pulled",
        () -> {
          offers(MANY)
              .sorted((a, b) -> b.price() - a.price())
              .gather(Gatherers.windowFixed(10))
              .limit(2)
              .toList();
          return pulled;
        });
    show(
        "P2 pulled so far, when batch 1, 2 is handled",
        () -> {
          var at = new ArrayList<Integer>();
          offers(MANY)
              .gather(Gatherers.windowFixed(10))
              .limit(2)
              .forEach(_ -> at.add(pulled.get()));
          return at;
        });
  }

  static void distinct() {
    section("3 the same flight from two suppliers");
    var in =
        List.of(
            new Offer("XA1", "alpha", 900),
            new Offer("XB2", "beta", 700),
            new Offer("XA1", "gamma", 800));
    show("P3 distinct()", () -> prices(in.stream().distinct().toList()));
    var distinct = Mine.distinctBy(Offer::flightNo);
    show("P3 distinctBy(flightNo)", () -> prices(in.stream().gather(distinct).toList()));
    show("P3 the same gatherer again", () -> prices(in.stream().gather(distinct).toList()));
    show(
        "P3 toList + putIfAbsent loop",
        () -> prices(Loops.distinctBy(in.stream(), Offer::flightNo)));
    var seen = new HashSet<String>();
    Predicate<Offer> firstSeen = o -> seen.add(o.flightNo());
    show("P3 filter(seen::add)", () -> prices(in.stream().filter(firstSeen).toList()));
    show("P3 the same predicate again", () -> prices(in.stream().filter(firstSeen).toList()));
    show(
        "   keep the cheapest: sorted + distinctBy",
        () ->
            prices(in.stream().sorted((a, b) -> a.price() - b.price()).gather(distinct).toList()));
    show(
        "   keep the cheapest: toMap with a merge, no gatherer",
        () ->
            prices(
                in.stream()
                    .collect(
                        collectingAndThen(
                            toMap(
                                Offer::flightNo,
                                Function.identity(),
                                (a, b) -> a.price() <= b.price() ? a : b,
                                LinkedHashMap::new),
                            m -> List.copyOf(m.values())))));
    show(
        "   distinctBy + limit(5) of " + MANY + ": pulled",
        () -> {
          offers(MANY).gather(distinct).limit(5).toList();
          return pulled;
        });
  }

  static void shortCircuitMistakes() {
    section("4 mistakes in a hand-written gatherer, " + MANY + " offers");
    show(
        "P4 push result ignored, limit(5): kept, pulled",
        () -> offers(MANY).gather(Mine.deafCopy()).limit(5).toList().size() + ", " + pulled);
    show(
        "   push result ignored, before a gatherer that stops: kept, pulled",
        () ->
            offers(MANY).gather(Mine.deafCopy()).gather(Mine.whileCheap(4)).toList().size()
                + ", "
                + pulled);
    show(
        "   the same with collect(): kept, pulled",
        () ->
            offers(MANY).gather(Mine.deafCopy()).gather(Mine.whileCheap(4)).collect(toList()).size()
                + ", "
                + pulled);
    for (var heeds : List.of(true, false))
      show(
          "   one offer becomes 100, limit(5), push result "
              + (heeds ? "used" : "ignored")
              + ": pushes",
          () -> {
            var pushes = new AtomicInteger();
            offers(MANY).gather(Mine.hundredfold(heeds, pushes)).limit(5).toList();
            return pushes;
          });
    // prices are 0, 1, 2, ...: 0+1+2+3+4 = 10
    show(
        "P5 budget, Integrator.of: kept, pulled",
        () -> offers(MANY).gather(Mine.withinBudget(10)).toList().size() + ", " + pulled);
    show(
        "P5 budget, wrongly ofGreedy: kept, pulled",
        () ->
            offers(MANY).gather(Mine.withinBudgetCalledGreedy(10)).toList().size() + ", " + pulled);
    UnaryOperator<Stream<Offer>> upDown =
        s -> s.map(o -> new Offer(o.flightNo(), o.supplier(), o.price() % 10));
    show(
        "   price <= 3, prices 0-9 repeating, of: kept, pulled",
        () ->
            upDown.apply(offers(MANY)).gather(Mine.whileCheap(3)).toList().size() + ", " + pulled);
    show(
        "   same, wrongly ofGreedy, toList(): kept, pulled",
        () ->
            upDown.apply(offers(MANY)).gather(Mine.whileCheapCalledGreedy(3)).toList().size()
                + ", "
                + pulled);
    show(
        "   same, wrongly ofGreedy, collect(): kept, pulled",
        () ->
            upDown
                    .apply(offers(MANY))
                    .gather(Mine.whileCheapCalledGreedy(3))
                    .collect(toList())
                    .size()
                + ", "
                + pulled);
  }

  static void parallel() {
    section("5 parallel streams, " + ROUNDS + " rounds each");
    var distinct = offers(MANY).gather(Mine.distinctBy(Offer::flightNo)).toList();
    var windows = offers(MANY).gather(Gatherers.windowFixed(7)).toList();
    show(
        "P6 distinctBy, no combiner: wrong rounds",
        () -> wrong(distinct, s -> s.gather(Mine.distinctBy(Offer::flightNo))));
    show(
        "P6 windowFixed: wrong rounds",
        () -> wrong(windows, s -> s.gather(Gatherers.windowFixed(7))));
    Set<Thread> threads = ConcurrentHashMap.newKeySet();
    show(
        "P6 map before distinctBy ran on several threads",
        () -> {
          for (int i = 0; i < ROUNDS; i++)
            offers(MANY)
                .parallel()
                .map(o -> {
                  threads.add(Thread.currentThread());
                  return o;
                })
                .gather(Mine.distinctBy(Offer::flightNo))
                .toList();
          return threads.size() > 1;
        });
    show(
        "P6 filter(concurrent set::add): wrong rounds",
        () ->
            wrong(
                distinct,
                s -> {
                  Set<String> seen = ConcurrentHashMap.newKeySet();
                  return s.filter(o -> seen.add(o.flightNo()));
                }));
    show(
        "P6 distinctBy with a naive combiner: rounds with duplicates",
        () ->
            rounds(
                s -> s.gather(Mine.distinctByWithNaiveCombiner(Offer::flightNo)),
                kept -> kept.size() > distinct.size()));
    show(
        "   the naive combiner in a sequential stream",
        () ->
            offers(MANY)
                    .gather(Mine.distinctByWithNaiveCombiner(Offer::flightNo))
                    .toList()
                    .equals(distinct)
                ? "right"
                : "wrong");
    show(
        "   windowFixed(10) + limit(2), parallel: pulled",
        () -> {
          offers(MANY).parallel().gather(Gatherers.windowFixed(10)).limit(2).toList();
          return pulled;
        });
  }

  static <R> int wrong(List<R> expected, Function<Stream<Offer>, Stream<R>> pipeline) {
    return rounds(pipeline, kept -> !kept.equals(expected));
  }

  static <R> int rounds(Function<Stream<Offer>, Stream<R>> pipeline, Predicate<List<R>> isWrong) {
    int wrong = 0;
    for (int i = 0; i < ROUNDS; i++)
      if (isWrong.test(pipeline.apply(offers(MANY).parallel()).toList())) wrong++;
    return wrong;
  }

  static void sequenced() {
    section("6 sequenced collections");
    var list = new ArrayList<>(List.of("a", "b"));
    var back = list.reversed();
    list.add("late");
    show("P7 reversed() taken before add", () -> back);
    show(
        "P7 the list after removing \"a\" from the reversed view",
        () -> {
          back.remove("a");
          return list;
        });
    show("P7 empty list: getFirst()", () -> new ArrayList<>().getFirst());
    show("P7 empty list: get(0)", () -> new ArrayList<>().get(0));
    show("P7 empty LinkedHashMap: firstEntry()", () -> new LinkedHashMap<>().firstEntry());
    show(
        "P7 TreeSet.addFirst",
        () -> {
          new TreeSet<>(Set.of("b")).addFirst("a");
          return "ok";
        });
    show(
        "   HashSet.getFirst",
        () ->
            Javac.compile(
                "class A { Object f(java.util.HashSet<String> s) { return s.getFirst(); } }"));
  }

  static class Client {
    static int opened;
    final String seenByParent;

    Client() {
      opened++;
      seenByParent = "url=" + url();
    } // calls an overridable method: bad, and common

    String url() {
      return "none";
    }
  }

  static class AssignsAfter extends Client {
    final String url;

    AssignsAfter(String url) {
      super();
      if (url.isEmpty()) throw new IllegalArgumentException("empty url");
      this.url = url;
    }

    @Override
    String url() {
      return url;
    }
  }

  static class AssignsBefore extends Client {
    final String url;

    AssignsBefore(String url) {
      if (url.isEmpty()) throw new IllegalArgumentException("empty url");
      this.url = url;
      super();
    }

    @Override
    String url() {
      return url;
    }
  }

  static void constructors() {
    section("7 code before super()");
    show(
        "P8 final field assigned after super(): parent saw",
        () -> new AssignsAfter("http://a").seenByParent);
    show(
        "P8 final field assigned before super(): parent saw",
        () -> new AssignsBefore("http://a").seenByParent);
    Client.opened = 0;
    show("P8 bad argument, checked after super()", () -> new AssignsAfter(""));
    show("   ... parent constructors that ran", () -> Client.opened);
    Client.opened = 0;
    show("P8 bad argument, checked before super()", () -> new AssignsBefore(""));
    show("   ... parent constructors that ran", () -> Client.opened);
    show("P8 before super(): assign a plain field", () -> before("i = 1; super();"));
    show("P8 before super(): read an own field", () -> before("int x = i; super();"));
    show("P8 before super(): call an own method", () -> before("m(); super();"));
    show("P8 before super(): assign a field with an initializer", () -> before("j = 1; super();"));
    show("P8 before super(): return", () -> before("if (n > 0) return; super();"));
    show("P8 super() inside try", () -> before("try { super(); } catch (RuntimeException e) { }"));
    show("   before super(): call a static method", () -> before("s(); super();"));
    show(
        "   record, compact constructor with this.x = x",
        () -> Javac.compile("record R(int x) { R { if (x < 0) x = 0; this.x = x; } }"));
    show(
        "   record, extra constructor, code before this()",
        () ->
            Javac.compile(
                "record R(int x) { R(String s) { var t = s.strip(); this(t.length()); } }"));
  }

  static String before(String body) {
    return Javac.compile(
        "class A { int i; int j = 5; void m() {} static void s() {} A(int n) { " + body + " } }");
  }

  static void unnamed() throws Exception {
    section("8 the unnamed variable _");
    show("P9 declared twice in one block", () -> block("var _ = 1; var _ = 2;"));
    show("P9 read it", () -> block("var _ = 1; System.out.println(_);"));
    show("P9 as a field", () -> Javac.compile("class A { int _; }"));
    show("P9 as a method parameter", () -> Javac.compile("class A { void f(int _) {} }"));
    var types =
        "sealed interface S {} record A(int n) implements S {} record B(int n) implements S {} ";
    show(
        "P9 case A _, B _ ->",
        () ->
            Javac.compile(
                types + "class X { int f(S s) { return switch (s) { case A _, B _ -> 1; }; } }"));
    show(
        "   case A a, B b ->",
        () ->
            Javac.compile(
                types + "class X { int f(S s) { return switch (s) { case A a, B b -> 1; }; } }"));
    for (var how : List.of("submit", "execute")) {
      var err = new ByteArrayOutputStream();
      var realErr = System.err;
      System.setErr(new PrintStream(err, true));
      try (var pool = Executors.newFixedThreadPool(1)) {
        Runnable failing =
            () -> {
              throw new IllegalStateException("lost");
            };
        if (how.equals("submit")) {
          var _ = pool.submit(failing);
        } else pool.execute(failing);
      }
      Thread.sleep(200); // the dying thread prints after the pool has let go of it
      System.setErr(realErr);
      show(
          "P9 " + how + " of a failing task: first line on stderr",
          () -> err.toString().lines().findFirst().orElse("(nothing)"));
    }
  }

  static String block(String body) {
    return Javac.compile("class A { void f() { " + body + " } }");
  }

  static void versions() {
    section("9 first release that accepts it without preview");
    var features = new LinkedHashMap<String, String>();
    features.put(
        "list.getFirst()",
        "class A { Object f(java.util.List<String> l) { return l.getFirst(); } }");
    features.put("var _ = 1", "class A { void f() { var _ = 1; } }");
    features.put(
        "stream.gather(...)",
        "class A { Object f(java.util.stream.Stream<String> s) { return"
            + " s.gather(java.util.stream.Gatherers.windowFixed(2)); } }");
    features.put("code before super()", "class A { A() { int x = 1; super(); } }");
    features.forEach((name, code) ->
        show(
            "   " + name,
            () ->
                IntStream.rangeClosed(17, 25)
                    .filter(v -> Javac.compile(code, "--release", "" + v).equals("compiles"))
                    .boxed()
                    .findFirst()
                    .orElseThrow()));
  }

  static String prices(List<Offer> offers) {
    return offers.stream().map(o -> o.flightNo() + "=" + o.price()).toList().toString();
  }

  static void section(String s) {
    System.out.println("\n== " + s);
  }

  static void show(String what, Callable<?> c) {
    String out;
    try {
      out = String.valueOf(c.call());
    } catch (Throwable t) {
      out = "ERROR " + t.getClass().getSimpleName() + ": " + t.getMessage();
    }
    System.out.printf("%-66s -> %s%n", what, out);
  }
}
