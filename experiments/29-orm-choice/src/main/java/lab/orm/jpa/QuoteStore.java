package lab.orm.jpa;

import java.math.BigDecimal;
import lab.orm.model.Quote;
import lab.orm.model.Quotes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class QuoteStore implements Quotes {
    private final QuoteRepository quotes;

    @Override
    public long save(Quote quote) {
        return quotes.save(QuoteEntity.of(quote)).getId();
    }

    @Override
    public Quote get(long id) {
        return quotes.findWithOffers(id).map(QuoteEntity::toQuote).orElse(null);
    }

    @Override
    public void changePrice(long quoteId, long offerId, BigDecimal price) {
        quotes.findWithOffers(quoteId).ifPresent(q -> {
            for (var offer : q.getOffers()) if (offer.getId() == offerId) offer.setPrice(price);
        });
    }
}
