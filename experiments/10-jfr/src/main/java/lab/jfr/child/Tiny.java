package lab.jfr.child;

/** Args: warm-up calls, measured calls. Prints ns per call and a value that depends on every call. */
public class Tiny {
    static int mix(int x) {
        x ^= x << 13;
        x ^= x >>> 17;
        return x ^ x << 5;
    }

    static int loop(int x, int n) {
        for (int i = 0; i < n; i++) x = mix(x);
        return x;
    }

    public static void main(String[] args) {
        int warmUp = Integer.parseInt(args[0]), n = Integer.parseInt(args[1]);
        int x = 1;
        for (int i = 0; i < 20; i++) x = loop(x, warmUp / 20);
        long t = System.nanoTime();
        x = loop(x, n);
        long ns = System.nanoTime() - t;
        System.out.println("R " + (double) ns / n + " " + x);
    }
}
