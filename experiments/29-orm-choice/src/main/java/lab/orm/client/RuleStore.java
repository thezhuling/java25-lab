package lab.orm.client;

import java.math.BigDecimal;
import lab.orm.model.Rule;
import lab.orm.model.Rules;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class RuleStore implements Rules {
  private final JdbcClient jdbc;

  @Override
  public Rule add(Rule rule) {
    var key = new GeneratedKeyHolder();
    jdbc.sql(
            "insert into markup_rule (supplier, carrier, markup, active) values (:supplier,"
                + " :carrier, :markup, :active)")
        .paramSource(rule)
        .update(key);
    return new Rule(
        key.getKey().longValue(), rule.supplier(), rule.carrier(), rule.markup(), rule.active());
  }

  @Override
  public Rule get(long id) {
    return jdbc.sql("select id, supplier, carrier, markup, active from markup_rule where id = :id")
        .param("id", id)
        .query(Rule.class)
        .optional()
        .orElse(null);
  }

  @Override
  public void changeMarkup(long id, BigDecimal markup) {
    jdbc.sql("update markup_rule set markup = :markup where id = :id")
        .param("markup", markup)
        .param("id", id)
        .update();
  }

  @Override
  public void delete(long id) {
    jdbc.sql("delete from markup_rule where id = :id").param("id", id).update();
  }
}
