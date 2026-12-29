package lab.gatherers;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Gatherer;
import java.util.stream.Gatherer.Integrator;

/** Gatherers written by hand: the right ones, and the same with a typical mistake. */
class Mine {
  /**
   * Keeps the first element of every key. Remembers all keys, so not for endless input with ever
   * new keys.
   */
  static <T, K> Gatherer<T, ?, T> distinctBy(Function<? super T, ? extends K> key) {
    return Gatherer.ofSequential(
        HashSet<K>::new,
        Integrator.<Set<K>, T, T>ofGreedy(
            (seen, t, out) -> !seen.add(key.apply(t)) || out.push(t)));
  }

  /**
   * Mistake: claims to be parallel, but every part of the input has its own set and has already
   * pushed.
   */
  static <T, K> Gatherer<T, ?, T> distinctByWithNaiveCombiner(
      Function<? super T, ? extends K> key) {
    return Gatherer.of(
        HashSet<K>::new,
        Integrator.<Set<K>, T, T>ofGreedy((seen, t, out) -> !seen.add(key.apply(t)) || out.push(t)),
        (left, right) -> {
          left.addAll(right);
          return left;
        },
        (_, _) -> {});
  }

  /** Mistake: ignores that push says "no more, thanks". */
  static <T> Gatherer<T, ?, T> deafCopy() {
    return Gatherer.ofSequential(
        Integrator.<Void, T, T>ofGreedy((_, t, out) -> {
          out.push(t);
          return true;
        }));
  }

  /** Many outputs for one input: nobody can interrupt this loop from outside. */
  static <T> Gatherer<T, ?, T> hundredfold(boolean heedsPush, AtomicInteger pushes) {
    return Gatherer.ofSequential(
        Integrator.<Void, T, T>ofGreedy((_, t, out) -> {
          for (int i = 0; i < 100; i++) {
            pushes.incrementAndGet();
            if (!out.push(t) && heedsPush) return false;
          }
          return true;
        }));
  }

  /** Passes offers on until the budget is used up. */
  static Gatherer<Offer, ?, Offer> withinBudget(int budget) {
    return Gatherer.ofSequential(
        () -> new int[1],
        Integrator.of((spent, o, out) -> (spent[0] += o.price()) <= budget && out.push(o)));
  }

  /** Mistake: it stops on its own, so it is not greedy. */
  static Gatherer<Offer, ?, Offer> withinBudgetCalledGreedy(int budget) {
    return Gatherer.ofSequential(
        () -> new int[1],
        Integrator.ofGreedy((spent, o, out) -> (spent[0] += o.price()) <= budget && out.push(o)));
  }

  /** Same pair without state: stop at the first expensive offer. */
  static Gatherer<Offer, ?, Offer> whileCheap(int max) {
    return Gatherer.ofSequential(
        Integrator.<Void, Offer, Offer>of((_, o, out) -> o.price() <= max && out.push(o)));
  }

  static Gatherer<Offer, ?, Offer> whileCheapCalledGreedy(int max) {
    return Gatherer.ofSequential(
        Integrator.<Void, Offer, Offer>ofGreedy((_, o, out) -> o.price() <= max && out.push(o)));
  }
}
