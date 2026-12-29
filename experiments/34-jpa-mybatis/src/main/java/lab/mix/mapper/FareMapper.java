package lab.mix.mapper;

import java.math.BigDecimal;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultType;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.session.ResultHandler;

@Mapper
public interface FareMapper {
  @Select("select price from fare where id = #{id}")
  BigDecimal price(long id);

  /** The same SQL as price, but another statement for MyBatis. */
  @Select("select price from fare where id = #{id}")
  BigDecimal samePrice(long id);

  @Select("select price from fare where id = #{id}")
  @Options(flushCache = Options.FlushCachePolicy.TRUE)
  BigDecimal freshPrice(long id);

  @Select("select price from fare where id = #{id} for update")
  BigDecimal lockedPrice(long id);

  @Select("select id, price, note from fare where id = #{id}")
  FareBean bean(long id);

  @Select("select id, price, note from fare order by id")
  List<FareLine> lines();

  @Select("select count(*) from promo where code = #{code}")
  int promos(String code);

  @Update("update fare set price = #{price} where id = #{id}")
  int setPrice(@Param("id") long id, @Param("price") BigDecimal price);

  @Update("update fare set price = #{price}, version = version + 1 where id = #{id}")
  int setPriceAndVersion(@Param("id") long id, @Param("price") BigDecimal price);

  @Update("update promo set percent = percent + 1")
  int touchPromos();

  @Select("select connection_id()")
  @ResultType(Long.class)
  void eachConnection(ResultHandler<Long> handler);
}
