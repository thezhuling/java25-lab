package lab.jfr.child;

/** The business code. Nothing in here measures anything. */
public class Shop implements Quoter {
    @Timed
    @Override public int search(int id) { return sleep(id, 4); }

    public int price(int id) { return spin(id, 1_000_000); }

    /** Every fourth call fails. */
    public int reserve(int id) {
        int r = spin(id, 1_000_000);
        if (id % 4 == 0) throw new IllegalStateException("sold out");
        return r;
    }

    public int growing(int ms) { return sleep(ms, ms); }

    static int sleep(int id, long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return id;
    }

    static int spin(int id, long ns) {
        long until = System.nanoTime() + ns;
        while (System.nanoTime() < until) id = id * 31 + 7;
        return id;
    }
}
