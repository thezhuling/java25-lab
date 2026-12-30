package lab.modern.model;

import java.time.LocalDate;
import java.util.List;

public record Quote(
    Long id,
    String from,
    String to,
    LocalDate departDate,
    int adults,
    Offer cheapest,
    List<Offer> offers,
    List<SupplierStatus> suppliers) {

  public Quote {
    offers = List.copyOf(offers);
    suppliers = suppliers == null ? null : List.copyOf(suppliers);
  }

  public Quote withId(Long id) {
    return new Quote(id, from, to, departDate, adults, cheapest, offers, suppliers);
  }
}
