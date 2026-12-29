package lab.bulk;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** One row without its id. The table has ten columns. */
record Fare(
    String origin,
    String destination,
    String carrier,
    String flightNo,
    BigDecimal price,
    String currency,
    String baggage,
    LocalDateTime departAt,
    LocalDateTime createdAt) {
  static final String COLUMNS =
      "origin, destination, carrier, flight_no, price, currency, baggage, depart_at, created_at";
  static final String INSERT =
      "insert into %s (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?)";
  static final String INSERT_NAMED =
      "insert into %s ("
          + COLUMNS
          + ") values (:origin, :destination, :carrier, :flightNo, :price, :currency, :baggage,"
          + " :departAt, :createdAt)";
  private static final LocalDateTime DEPART = LocalDateTime.of(2031, 7, 1, 8, 30),
      CREATED = LocalDateTime.of(2031, 6, 1, 0, 0);

  static Fare of(int i) {
    return new Fare(
        "HKG",
        "SIN",
        "Cathay",
        "F%07d".formatted(i),
        BigDecimal.valueOf(100_00 + i % 1000, 2),
        "CNY",
        i % 2 == 0 ? "20kg" : null,
        DEPART.plusMinutes(i % 1000),
        CREATED);
  }

  static List<Fare> list(int n) {
    var list = new ArrayList<Fare>(n);
    for (int i = 0; i < n; i++) list.add(of(i));
    return list;
  }

  Object[] values() {
    return new Object[] {
      origin, destination, carrier, flightNo, price, currency, baggage, departAt, createdAt
    };
  }
}
