package lab.arrays;

import java.util.List;
import org.springframework.lang.Nullable;

class OldInGenerics {
    static int size(List<@Nullable String> names) {
        return names.size();
    }
}
