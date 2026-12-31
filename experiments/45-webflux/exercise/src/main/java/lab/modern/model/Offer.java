package lab.modern.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;

public record Offer(
    String supplier,
    String flightNo,
    String carrier,
    String cabin,
    BigDecimal price,
    String currency,
    String baggage,
    LocalDateTime departAt,
    Date validUntil) {
  public Offer withSupplier(String supplier) {
    return new Offer(
        supplier, flightNo, carrier, cabin, price, currency, baggage, departAt, validUntil);
  }
}
