package lab.orm.model;

import java.math.BigDecimal;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The transaction boundaries of all four versions are here and in the three interfaces next to this one. */
@Transactional
public interface Rules {
    Rule add(Rule rule);

    @Transactional(propagation = Propagation.SUPPORTS)
    Rule get(long id);

    void changeMarkup(long id, BigDecimal markup);

    void delete(long id);
}
