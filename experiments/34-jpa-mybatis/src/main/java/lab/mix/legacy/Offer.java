package lab.mix.legacy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;

/** The record of modern. */
public record Offer(
    String supplier,
    String flightNo,
    String carrier,
    String cabin,
    BigDecimal price,
    String currency,
    String baggage,
    LocalDateTime departAt,
    Date validUntil) {}
