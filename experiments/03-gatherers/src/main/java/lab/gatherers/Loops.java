package lab.gatherers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/** The same jobs without gatherers. */
class Loops {
    static <T> List<List<T>> batches(Stream<T> source, int size) {
        var all = source.toList();
        var out = new ArrayList<List<T>>();
        for (int i = 0; i < all.size(); i += size) out.add(all.subList(i, Math.min(i + size, all.size())));
        return out;
    }

    /** Lazy as well: a loop can stop early if it pulls from an iterator. */
    static <T> List<List<T>> firstBatches(Stream<T> source, int size, int count) {
        var out = new ArrayList<List<T>>();
        var batch = new ArrayList<T>();
        for (var it = source.iterator(); out.size() < count && it.hasNext(); ) {
            batch.add(it.next());
            if (batch.size() == size || !it.hasNext()) {
                out.add(List.copyOf(batch));
                batch.clear();
            }
        }
        return out;
    }

    static <T, K> List<T> distinctBy(Stream<T> source, Function<? super T, ? extends K> key) {
        var byKey = new LinkedHashMap<K, T>();
        for (var t : source.toList()) byKey.putIfAbsent(key.apply(t), t);
        return List.copyOf(byKey.values());
    }
}
