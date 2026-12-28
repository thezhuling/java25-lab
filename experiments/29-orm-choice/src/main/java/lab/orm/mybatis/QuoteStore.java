package lab.orm.mybatis;

import java.math.BigDecimal;
import lab.orm.model.Quote;
import lab.orm.model.Quotes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class QuoteStore implements Quotes {
    private final QuoteMapper quotes;

    @Override
    public long save(Quote quote) {
        var key = new Key();
        quotes.insert(quote, key);
        quotes.insertOffers(key.id, quote.offers());
        return key.id;
    }

    @Override
    public Quote get(long id) {
        return quotes.find(id);
    }

    @Override
    public void changePrice(long quoteId, long offerId, BigDecimal price) {
        quotes.updatePrice(quoteId, offerId, price);
    }
}
