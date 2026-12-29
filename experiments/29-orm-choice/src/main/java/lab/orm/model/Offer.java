package lab.orm.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("quote_offer")
public record Offer(
    @Id Long id,
    String supplier,
    String flightNo,
    String carrier,
    String cabin,
    BigDecimal price,
    LocalDateTime departAt) {}
