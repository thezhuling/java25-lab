package lab.mix.legacy;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BeanQuoteMapper {
  @Insert(
      "insert into quote(origin, destination, depart_date, adults) values (#{from}, #{to},"
          + " #{departDate}, #{adults})")
  @Options(useGeneratedKeys = true, keyProperty = "id")
  void insertQuote(QuoteBean quote);

  @Insert(
      "<script>insert into quote_offer(quote_id, supplier, flight_no, carrier, cabin, price,"
          + " currency, baggage, depart_at, valid_until) values <foreach collection='offers'"
          + " item='o' separator=','>(#{quoteId}, #{o.supplier}, #{o.flightNo}, #{o.carrier},"
          + " #{o.cabin}, #{o.price}, #{o.currency}, #{o.baggage}, #{o.departAt},"
          + " #{o.validUntil})</foreach></script>")
  void insertOffers(@Param("quoteId") long quoteId, @Param("offers") List<OfferBean> offers);

  @Select(
      "select id, origin as `from`, destination as `to`, depart_date, adults from quote where id ="
          + " #{id}")
  QuoteBean findQuote(long id);

  @Select(
      "select supplier, flight_no, carrier, cabin, price, currency, baggage, depart_at, valid_until"
          + " from quote_offer where quote_id = #{id} order by id")
  List<OfferBean> findOffers(long id);
}
