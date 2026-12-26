package lab.modern.store;

import java.util.List;
import lab.modern.model.Offer;
import lab.modern.model.Quote;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class QuoteStore {
    private final QuoteRows rows;

    @Transactional
    public void save(Quote quote) {
        QuoteRow row = new QuoteRow();
        BeanUtils.copyProperties(quote, row, "id", "offers");
        for (Offer offer : quote.getOffers()) {
            OfferRow o = new OfferRow();
            BeanUtils.copyProperties(offer, o);
            o.setQuote(row);
            row.getOffers().add(o);
        }
        quote.setId(rows.save(row).getId());
    }

    @Transactional(readOnly = true)
    public Quote find(long id) {
        return rows.findById(id).map(QuoteStore::toQuote).orElse(null);
    }

    private static Quote toQuote(QuoteRow row) {
        Quote quote = new Quote();
        BeanUtils.copyProperties(row, quote, "offers");
        List<Offer> offers = row.getOffers().stream().map(o -> {
            Offer offer = new Offer();
            BeanUtils.copyProperties(o, offer);
            return offer;
        }).toList();
        quote.setOffers(offers);
        quote.setCheapest(offers.isEmpty() ? null : offers.getFirst());
        return quote;
    }
}
