package lab.container;

import java.nio.file.Path;

/**
 * Three sections, every line starts with the number of the prediction it answers, extra lines with "--".
 * EXERCISE=some/classes/directory checks a solution of the exercise instead.
 */
public class Container {
    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        Kit.captureLogs();
        if (System.getenv("EXERCISE") != null) {
            System.exit(ExerciseCheck.run(Path.of(System.getenv("EXERCISE")).toAbsolutePath()) ? 0 : 1);
        }
        Registration.run();
        Candidates.run();
        Background.run();
        System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
    }
}
