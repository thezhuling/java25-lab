package lab.orm.mybatis;

import java.math.BigDecimal;
import lab.orm.model.Rule;
import lab.orm.model.Rules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class RuleStore implements Rules {
    private final RuleMapper rules;

    @Override
    public Rule add(Rule rule) {
        var key = new Key();
        rules.insert(rule, key);
        return new Rule(key.id, rule.supplier(), rule.carrier(), rule.markup(), rule.active());
    }

    @Override
    public Rule get(long id) {
        return rules.find(id);
    }

    @Override
    public void changeMarkup(long id, BigDecimal markup) {
        rules.updateMarkup(id, markup);
    }

    @Override
    public void delete(long id) {
        rules.delete(id);
    }
}
