package lab.orm.model;

import java.math.BigDecimal;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("markup_rule")
public record Rule(
        @Id
        Long id, String supplier, String carrier, BigDecimal markup, boolean active) {
}
