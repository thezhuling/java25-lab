package lab.orm.datajdbc;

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
        return rules.save(rule);
    }

    @Override
    public Rule get(long id) {
        return rules.findById(id).orElse(null);
    }

    @Override
    public void changeMarkup(long id, BigDecimal markup) {
        rules.findById(id).ifPresent(r -> rules.save(new Rule(r.id(), r.supplier(), r.carrier(), markup, r.active())));
    }

    @Override
    public void delete(long id) {
        rules.deleteById(id);
    }
}
