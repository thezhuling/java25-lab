package lab.structured;

import java.util.concurrent.StructuredTaskScope;

/** The way it was written on JDK 21 to 24. Most articles on the web still show this. */
class Old {
    public static void main(String[] args) throws Exception {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            var a = scope.fork(() -> "the old API works");
            scope.join().throwIfFailed();
            System.out.println(a.get());
        }
    }
}
