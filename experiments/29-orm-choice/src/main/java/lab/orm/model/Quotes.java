package lab.orm.model;

import java.math.BigDecimal;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public interface Quotes {
    long save(Quote quote);

    /** Not SUPPORTS: three of the four versions need two queries, and both must see the same state. */
    @Transactional(readOnly = true)
    Quote get(long id);

    void changePrice(long quoteId, long offerId, BigDecimal price);
}
