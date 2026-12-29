package lab.orm.client;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lab.orm.model.Offer;
import lab.orm.model.Quote;
import lab.orm.model.Quotes;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class QuoteStore implements Quotes {
  private final JdbcClient jdbc;

  @Override
  public long save(Quote quote) {
    var key = new GeneratedKeyHolder();
    jdbc.sql(
            "insert into quote (origin, destination, depart_date, adults) values (:origin,"
                + " :destination, :departDate, :adults)")
        .paramSource(quote)
        .update(key);
    long id = key.getKey().longValue();
    var offers =
        jdbc.sql(
                """
                insert into quote_offer (quote_id, supplier, flight_no, carrier, cabin, price, depart_at)
                values (?, ?, ?, ?, ?, ?, ?)\
                """)
            .batch();
    for (var o : quote.offers())
      offers.entry(
          List.of(id, o.supplier(), o.flightNo(), o.carrier(), o.cabin(), o.price(), o.departAt()));
    offers.update();
    return id;
  }

  @Override
  public Quote get(long id) {
    var offers =
        jdbc.sql(
                "select id, supplier, flight_no, carrier, cabin, price, depart_at from quote_offer"
                    + " where quote_id = :id")
            .param("id", id)
            .query(Offer.class)
            .set();
    return jdbc.sql("select id, origin, destination, depart_date, adults from quote where id = :id")
        .param("id", id)
        .query((rs, _) ->
            new Quote(
                rs.getLong("id"),
                rs.getString("origin"),
                rs.getString("destination"),
                rs.getObject("depart_date", LocalDate.class),
                rs.getInt("adults"),
                offers))
        .optional()
        .orElse(null);
  }

  @Override
  public void changePrice(long quoteId, long offerId, BigDecimal price) {
    jdbc.sql("update quote_offer set price = :price where id = :id and quote_id = :quoteId")
        .param("price", price)
        .param("id", offerId)
        .param("quoteId", quoteId)
        .update();
  }
}
