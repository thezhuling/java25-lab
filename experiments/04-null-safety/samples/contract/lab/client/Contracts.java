package lab.client;

import org.jspecify.annotations.Nullable;
import org.springframework.lang.Contract;
import org.springframework.util.Assert;

class Contracts {
    static int springAssert(@Nullable String s) {
        Assert.notNull(s, "s is required");
        return s.length();
    }

    static int ownWithout(@Nullable String s) {
        require(s);
        return s.length();
    }

    static int ownWith(@Nullable String s) {
        requireContract(s);
        return s.length();
    }

    static void require(@Nullable Object o) {
        if (o == null) throw new IllegalArgumentException();
    }

    @Contract("null -> fail")
    static void requireContract(@Nullable Object o) {
        if (o == null) throw new IllegalArgumentException();
    }
}
