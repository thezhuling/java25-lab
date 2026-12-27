package lab.quote;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

class FareBook {
    private final Map<String, List<Fare>> byRoute;
    private final Map<String, Integer> seats;

    FareBook(Map<String, List<Fare>> byRoute, Map<String, Integer> seats) {
        this.byRoute = byRoute;
        this.seats = seats;
    }

    int count(String route) {
        return byRoute.get(route).size();
    }

    @Nullable Fare cheapest(String route) {
        List<Fare> fares = byRoute.get(route);
        if (fares == null || fares.isEmpty()) return null;
        return fares.stream().min(Comparator.comparing(Fare::price)).get();
    }

    int seatsLeft(String flightNo) {
        return seats.get(flightNo);
    }
}
