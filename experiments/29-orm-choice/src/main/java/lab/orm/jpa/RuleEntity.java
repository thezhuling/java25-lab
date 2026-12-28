package lab.orm.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lab.orm.model.Rule;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "markup_rule")
@Getter
@Setter
class RuleEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String supplier;
    private String carrier;
    private BigDecimal markup;
    private boolean active;

    static RuleEntity of(Rule rule) {
        var e = new RuleEntity();
        e.supplier = rule.supplier();
        e.carrier = rule.carrier();
        e.markup = rule.markup();
        e.active = rule.active();
        return e;
    }

    Rule toRule() {
        return new Rule(id, supplier, carrier, markup, active);
    }
}
