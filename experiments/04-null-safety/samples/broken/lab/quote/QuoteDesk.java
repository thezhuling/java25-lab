package lab.quote;

class QuoteDesk {
    private final FareBook book;
    private String currency;

    QuoteDesk(FareBook book) {
        this.book = book;
    }

    String cheapestLine(String route) {
        Fare fare = book.cheapest(route);
        return label(fare, "cheapest");
    }

    String plainLine(Fare fare) {
        return label(fare, null);
    }

    String money(Fare fare) {
        return fare.price() + " " + currency.toUpperCase();
    }

    private String label(Fare fare, String note) {
        return fare.flightNo() + " " + note.strip();
    }
}
