package lab.headers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;

/** The classes that are measured. The last five have the same fields as those of modern. */
class Shapes {
  record OneInt(int a) {}

  record TwoInts(int a, int b) {}

  static class Parent {
    long id;
  }

  /** Its int fits into the hole that a header of 12 bytes leaves in the parent. */
  static class Child extends Parent {
    int n;
  }

  static class Flags extends Parent {
    boolean a, b, c, d, e;
  }

  record Offer(
      String supplier,
      String flightNo,
      String carrier,
      String cabin,
      BigDecimal price,
      String currency,
      String baggage,
      LocalDateTime departAt,
      Date validUntil) {}

  record Quote(
      Long id,
      String from,
      String to,
      LocalDate departDate,
      int adults,
      Offer cheapest,
      List<Offer> offers,
      List<Object> suppliers) {}

  record QuoteQuery(String from, String to, LocalDate departDate, Integer adults) {}

  static class QuoteRow {
    Long id;
    String from, to;
    LocalDate departDate;
    int adults;
    List<OfferRow> offers;
  }

  static class OfferRow {
    Long id;
    QuoteRow quote;
    String supplier, flightNo, carrier, cabin;
    BigDecimal price;
    String currency, baggage;
    LocalDateTime departAt;
    Date validUntil;
  }

  /** What one supplier answer leaves behind: nine references, and five objects of its own. */
  static Offer offer(int i) {
    return new Offer(
        "alpha",
        new String(new char[] {'X', 'A', digit(i / 100), digit(i / 10), digit(i)}),
        "Demo Air",
        "ECONOMY",
        BigDecimal.valueOf(10_000 + i % 90_000, 2),
        "CNY",
        "20kg",
        LocalDateTime.of(2031, 7, 1 + i % 28, 8, 1 + i % 59),
        new Date(1_900_000_000_000L + i));
  }

  private static char digit(int i) {
    return (char) ('0' + i % 10);
  }

  /** Bytes of one offer with everything it owns, by hand. */
  static long offerByHand(int header) {
    long sum = Sizes.arrayByHand(byte.class, 5, header, 4); // the text of flightNo
    for (var c :
        List.of(
            Offer.class,
            String.class,
            BigDecimal.class,
            LocalDateTime.class,
            LocalDate.class,
            java.time.LocalTime.class,
            Date.class)) sum += Sizes.byHand(c, header, 4);
    return sum;
  }
}
