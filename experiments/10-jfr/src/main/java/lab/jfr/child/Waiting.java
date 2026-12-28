package lab.jfr.child;

/** One round: wait 60 ms once, wait 5 ms ten times, compute 20 ms. */
public class Waiting {
    static int sink;

    public static void main(String[] args) {
        int rounds = Integer.parseInt(args[0]);
        for (int i = 0; i < rounds; i++) {
            fetch(i);
            for (int k = 0; k < 10; k++) poll(i);
            compute(i);
        }
    }

    static void fetch(int i) {
        var event = new SupplierCall();
        event.begin();
        Shop.sleep(i, 60);
        event.end();
        if (event.shouldCommit()) {
            event.supplier = i % 2 == 0 ? "alpha" : "beta";
            event.offers = i;
            event.commit();
        }
    }

    static void poll(int i) { Shop.sleep(i, 5); }

    static void compute(int i) { sink += Shop.spin(i, 20_000_000); }
}
