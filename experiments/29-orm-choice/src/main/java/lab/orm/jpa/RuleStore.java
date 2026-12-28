package lab.orm.jpa;

import java.math.BigDecimal;
import lab.orm.model.Rule;
import lab.orm.model.Rules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class RuleStore implements Rules {
    private final RuleRepository rules;

    @Override
    public Rule add(Rule rule) {
        return rules.save(RuleEntity.of(rule)).toRule();
    }

    @Override
    public Rule get(long id) {
        return rules.findById(id).map(RuleEntity::toRule).orElse(null);
    }

    @Override
    public void changeMarkup(long id, BigDecimal markup) {
        rules.findById(id).ifPresent(r -> r.setMarkup(markup));
    }

    @Override
    public void delete(long id) {
        rules.deleteById(id);
    }
}
