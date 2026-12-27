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
        return byRoute.getOrDefault(route, List.of()).size();
    }

    @Nullable Fare cheapest(String route) {
        return byRoute.getOrDefault(route, List.of()).stream().min(Comparator.comparing(Fare::price)).orElse(null);
    }

    int seatsLeft(String flightNo) {
        return seats.getOrDefault(flightNo, 0);
    }
}
