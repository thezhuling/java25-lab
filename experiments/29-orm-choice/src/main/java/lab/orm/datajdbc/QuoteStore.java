package lab.orm.datajdbc;

import java.math.BigDecimal;
import java.util.stream.Collectors;
import lab.orm.model.Offer;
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
    return quotes.save(quote).id();
  }

  @Override
  public Quote get(long id) {
    return quotes.findById(id).orElse(null);
  }

  @Override
  public void changePrice(long quoteId, long offerId, BigDecimal price) {
    quotes
        .findById(quoteId)
        .ifPresent(q -> {
          var offers =
              q.offers().stream()
                  .map(o ->
                      o.id() != offerId
                          ? o
                          : new Offer(
                              o.id(),
                              o.supplier(),
                              o.flightNo(),
                              o.carrier(),
                              o.cabin(),
                              price,
                              o.departAt()))
                  .collect(Collectors.toSet());
          quotes.save(
              new Quote(q.id(), q.origin(), q.destination(), q.departDate(), q.adults(), offers));
        });
  }
}
