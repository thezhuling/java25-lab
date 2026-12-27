package lab.quote;

import org.jspecify.annotations.Nullable;

class QuoteDesk {
    private final FareBook book;
    private final String currency;

    QuoteDesk(FareBook book) {
        this(book, "cny");
    }

    QuoteDesk(FareBook book, String currency) {
        this.book = book;
        this.currency = currency;
    }

    String cheapestLine(String route) {
        Fare fare = book.cheapest(route);
        return fare == null ? "no fare" : label(fare, "cheapest");
    }

    String plainLine(Fare fare) {
        return label(fare, null);
    }

    String money(Fare fare) {
        return fare.price() + " " + currency.toUpperCase();
    }

    private String label(Fare fare, @Nullable String note) {
        return note == null ? fare.flightNo() : fare.flightNo() + " " + note.strip();
    }
}
