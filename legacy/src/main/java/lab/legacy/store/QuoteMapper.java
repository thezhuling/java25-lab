package lab.legacy.store;

import java.util.List;
import lab.legacy.model.Offer;
import lab.legacy.model.Quote;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QuoteMapper {
  @Insert(
      "insert into quote(origin, destination, depart_date, adults) values (#{from}, #{to},"
          + " #{departDate}, #{adults})")
  @Options(useGeneratedKeys = true, keyProperty = "id")
  void insertQuote(Quote quote);

  @Insert(
      "<script>insert into quote_offer(quote_id, supplier, flight_no, carrier, cabin, price,"
          + " currency, baggage, depart_at, valid_until) values <foreach collection='offers'"
          + " item='o' separator=','>(#{quoteId}, #{o.supplier}, #{o.flightNo}, #{o.carrier},"
          + " #{o.cabin}, #{o.price}, #{o.currency}, #{o.baggage}, #{o.departAt},"
          + " #{o.validUntil})</foreach></script>")
  void insertOffers(@Param("quoteId") long quoteId, @Param("offers") List<Offer> offers);

  @Select(
      "select id, origin as `from`, destination as `to`, depart_date, adults from quote where id ="
          + " #{id}")
  Quote findQuote(long id);

  @Select(
      "select supplier, flight_no, carrier, cabin, price, currency, baggage, depart_at, valid_until"
          + " from quote_offer where quote_id = #{id} order by id")
  List<Offer> findOffers(long id);
}
