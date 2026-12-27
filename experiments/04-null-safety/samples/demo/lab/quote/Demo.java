package lab.quote;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/** The same calls for the broken and for the fixed package. */
public class Demo {
    public static Map<String, Callable<Object>> calls() {
        var fare = new Fare("XA1", new BigDecimal("894.30"));
        var book = new FareBook(Map.of("HKG-TPE", List.of(fare)), Map.of("XA1", 3));
        var desk = new QuoteDesk(book);
        var calls = new LinkedHashMap<String, Callable<Object>>();
        calls.put("cheapestLine, known route", () -> desk.cheapestLine("HKG-TPE"));
        calls.put("cheapestLine, unknown route", () -> desk.cheapestLine("HKG-XXX"));
        calls.put("count, unknown route", () -> book.count("HKG-XXX"));
        calls.put("seatsLeft, unknown flight", () -> book.seatsLeft("XA9"));
        calls.put("plainLine", () -> desk.plainLine(fare));
        calls.put("money", () -> desk.money(fare));
        return calls;
    }
}
