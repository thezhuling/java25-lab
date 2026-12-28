package lab.orm.mybatis;

import java.math.BigDecimal;
import lab.orm.model.Rule;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface RuleMapper {
    void insert(Rule rule, Key key);

    Rule find(long id);

    void updateMarkup(long id, BigDecimal markup);

    void delete(long id);
}
