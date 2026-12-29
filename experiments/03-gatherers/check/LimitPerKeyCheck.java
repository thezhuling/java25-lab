import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Gatherer;
import java.util.stream.IntStream;
import lab.modern.LimitPerKey;

/// Checks the exercise of lesson 03, after bin/build modern:
///
/// ```
/// java -cp modern/target/classes experiments/03-gatherers/check/LimitPerKeyCheck.java
/// ```
///
/// Expects lab.modern.LimitPerKey, public, with:
///
/// ```
/// public static <T, K> Gatherer<T, ?, T> limitPerKey(int n, Function<? super T, ? extends K> key)
/// ```
public class LimitPerKeyCheck {
  record Fare(String supplier, int price) {}

  static int failed;

  public static void main(String[] args) {
    Gatherer<Fare, ?, Fare> two = LimitPerKey.limitPerKey(2, Fare::supplier);
    var in =
        List.of(
            new Fare("a", 1),
            new Fare("b", 2),
            new Fare("a", 3),
            new Fare("a", 4),
            new Fare("c", 5),
            new Fare("b", 6),
            new Fare("b", 7));
    var expected = List.of(in.get(0), in.get(1), in.get(2), in.get(4), in.get(5));
    check(
        "keeps the first 2 of each supplier, in order",
        in.stream().gather(two).toList().equals(expected));
    check(
        "the same gatherer works a second time", in.stream().gather(two).toList().equals(expected));

    var pulled = new AtomicInteger();
    IntStream.range(0, 1000)
        .peek(_ -> pulled.incrementAndGet())
        .mapToObj(i -> new Fare("s" + i, i))
        .gather(two)
        .limit(5)
        .toList();
    check("limit(5) pulls 5 of 1000, pulled " + pulled, pulled.get() == 5);

    var many = IntStream.range(0, 10_000).mapToObj(i -> new Fare("s" + i % 100, i)).toList();
    check(
        "right in 200 parallel rounds",
        IntStream.range(0, 200)
            .allMatch(
                _ -> many.parallelStream().gather(two).toList().equals(many.subList(0, 200))));
    System.exit(failed);
  }

  static void check(String what, boolean ok) {
    System.out.println((ok ? "ok      " : "FAILED  ") + what);
    if (!ok) failed = 1;
  }
}
