package lab.blind;

import org.jspecify.annotations.Nullable;

/** Proves that the checker was really on for this package. */
class Control {
    static int length(@Nullable String s) {
        return s.length();
    }
}
