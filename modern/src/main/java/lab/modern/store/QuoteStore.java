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
  public Quote save(Quote quote) {
    QuoteRow row = new QuoteRow();
    BeanUtils.copyProperties(quote, row, "id", "offers");
    for (Offer offer : quote.offers()) {
      OfferRow o = new OfferRow();
      BeanUtils.copyProperties(offer, o);
      o.setQuote(row);
      row.getOffers().add(o);
    }

    Long id = rows.save(row).getId();
    return quote.withId(id);
  }

  @Transactional(readOnly = true)
  public Quote find(long id) {
    return rows.findById(id).map(QuoteStore::toQuote).orElse(null);
  }

  private static Quote toQuote(QuoteRow row) {
    List<Offer> offers =
        row.getOffers().stream()
            .map(o ->
                new Offer(
                    o.getSupplier(),
                    o.getFlightNo(),
                    o.getCarrier(),
                    o.getCabin(),
                    o.getPrice(),
                    o.getCurrency(),
                    o.getBaggage(),
                    o.getDepartAt(),
                    o.getValidUntil()))
            .toList();

    return new Quote(
        row.getId(),
        row.getFrom(),
        row.getTo(),
        row.getDepartDate(),
        row.getAdults(),
        offers.isEmpty() ? null : offers.getFirst(),
        offers,
        null);
  }
}
