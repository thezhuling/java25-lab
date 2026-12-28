package lab.orm.mybatis;

import java.math.BigDecimal;
import java.util.Collection;
import lab.orm.model.Offer;
import lab.orm.model.Quote;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface QuoteMapper {
    void insert(Quote quote, Key key);

    void insertOffers(long quoteId, Collection<Offer> offers);

    Quote find(long id);

    void updatePrice(long quoteId, long offerId, BigDecimal price);
}
