package lab.legacy.store;

import java.util.List;
import lab.legacy.model.Offer;
import lab.legacy.model.Quote;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class QuoteStore {
    private final QuoteMapper mapper;

    @Transactional
    public void save(Quote quote) {
        mapper.insertQuote(quote);
        if (!quote.getOffers().isEmpty()) {
            mapper.insertOffers(quote.getId(), quote.getOffers());
        }
    }

    @Transactional(readOnly = true)
    public Quote find(long id) {
        Quote quote = mapper.findQuote(id);
        if (quote != null) {
            List<Offer> offers = mapper.findOffers(id);
            quote.setOffers(offers);
            quote.setCheapest(offers.isEmpty() ? null : offers.get(0));
        }
        return quote;
    }
}
