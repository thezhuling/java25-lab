package lab.mix.legacy;

import java.time.LocalDate;
import java.util.List;

/** The record of modern, without its suppliers. */
public record Quote(
    Long id,
    String from,
    String to,
    LocalDate departDate,
    int adults,
    Offer cheapest,
    List<Offer> offers) {
  public Quote {
    offers = List.copyOf(offers);
  }
}
