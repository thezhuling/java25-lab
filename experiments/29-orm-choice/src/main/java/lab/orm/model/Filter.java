package lab.orm.model;

import java.math.BigDecimal;
import java.util.List;

/** Null or empty means: no condition. */
public record Filter(String carrier, String cabin, BigDecimal maxPrice, List<String> suppliers) {
}
