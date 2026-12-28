package lab.structured;

import java.util.concurrent.StructuredTaskScope;

class Tiny {
    public static void main(String[] args) throws Exception {
        try (var scope = StructuredTaskScope.open()) {
            var a = scope.fork(() -> "a scope works");
            scope.join();
            System.out.println(a.get());
        }
    }
}
