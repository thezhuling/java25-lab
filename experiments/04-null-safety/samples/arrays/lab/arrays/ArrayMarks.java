package lab.arrays;

import org.jspecify.annotations.Nullable;

class ArrayMarks {
    static int jspecifyElements(@Nullable String[] a) {
        return a.length;
    }

    static int jspecifyArray(String @Nullable [] a) {
        return a.length;
    }

    @SuppressWarnings("deprecation")
    static int oldSpring(@org.springframework.lang.Nullable String[] a) {
        return a.length;
    }
}
