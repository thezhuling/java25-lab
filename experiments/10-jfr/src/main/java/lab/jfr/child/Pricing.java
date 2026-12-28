package lab.jfr.child;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;

/**
 * One request = 40 offers as text in, a sorted and priced answer out. One of the steps is far more expensive than it looks.
 * Args: slow|fixed, warm-up requests, measured requests, and optionally a .jfc name and the file for a recording of the measured part.
 */
public class Pricing {
    static boolean fixed;
    static final Pattern FLIGHT_NO = Pattern.compile("[A-Z0-9]{2}\\d{3,4}[A-Z]?");
    static final BigDecimal MARKUP = new BigDecimal("1.035");

    static class Offer {
        String flightNo, cabin;
        BigDecimal price;
    }

    public static void main(String[] args) throws Exception {
        fixed = args[0].equals("fixed");
        int warmUp = Integer.parseInt(args[1]), requests = Integer.parseInt(args[2]);
        var input = new ArrayList<String>();
        for (int i = 0; i < 40; i++) input.add("CX" + (100 + i * 7) + "|" + (i % 3 == 0 ? "C" : "Y") + "|" + (900 + i * 37 % 400) + ".50");

        long check = 0;
        var tenths = new StringBuilder("W");
        for (int k = 0; k < 10; k++) {
            long t = System.nanoTime();
            for (int i = 0; i < warmUp / 10; i++) check += handle(input).length();
            if (warmUp > 0) tenths.append(String.format(" %.1f", (System.nanoTime() - t) / 1e3 / (warmUp / 10)));
        }
        System.out.println(tenths);
        Recording recording = null;
        if (args.length > 3) {
            recording = new Recording(Configuration.getConfiguration(args[3]));
            var starter = new Thread(recording::start);   // starting allocates a lot, keep that off the thread we look at
            starter.start();
            starter.join();
        }
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long bytes = threads.getThreadAllocatedBytes(id), t = System.nanoTime();
        for (int i = 0; i < requests; i++) check += handle(input).length();
        long ns = System.nanoTime() - t;
        bytes = threads.getThreadAllocatedBytes(id) - bytes;
        if (recording != null) {
            recording.stop();
            recording.dump(Path.of(args[4]));
            recording.close();
        }
        System.out.println("R " + ns / 1e6 + " " + bytes / requests + " " + check);
    }

    static String handle(List<String> input) {
        List<Offer> offers = parse(input);
        offers.removeIf(o -> !validFlightNo(o.flightNo));
        applyMarkup(offers);
        offers.sort(Comparator.comparing((Offer o) -> o.price).thenComparing(o -> o.flightNo));
        return render(offers);
    }

    static List<Offer> parse(List<String> input) {
        var offers = new ArrayList<Offer>();
        for (String line : input) {
            int a = line.indexOf('|'), b = line.indexOf('|', a + 1);
            var o = new Offer();
            o.flightNo = line.substring(0, a);
            o.cabin = line.substring(a + 1, b);
            o.price = new BigDecimal(line.substring(b + 1));
            offers.add(o);
        }
        return offers;
    }

    /** The only line that differs between slow and fixed. */
    static boolean validFlightNo(String s) {
        return fixed ? FLIGHT_NO.matcher(s).matches() : s.matches("[A-Z0-9]{2}\\d{3,4}[A-Z]?");
    }

    static void applyMarkup(List<Offer> offers) {
        for (Offer o : offers) o.price = o.price.multiply(MARKUP).setScale(2, RoundingMode.HALF_UP);
    }

    static String render(List<Offer> offers) {
        var s = new StringBuilder();
        for (Offer o : offers) s.append(o.flightNo).append(' ').append(o.cabin).append(' ').append(o.price.toPlainString()).append('\n');
        return s.toString();
    }
}
