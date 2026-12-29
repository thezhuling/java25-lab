package lab.orm.model;

import java.math.BigDecimal;
import org.springframework.data.relational.core.mapping.Table;

/** One row of the search result: 6 of the 9 columns of quote_offer. */
@Table("quote_offer")
public record Hit(
    Long id, String supplier, String flightNo, String carrier, String cabin, BigDecimal price) {}
