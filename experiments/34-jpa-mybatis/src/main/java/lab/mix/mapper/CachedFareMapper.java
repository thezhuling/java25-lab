package lab.mix.mapper;

import org.apache.ibatis.annotations.CacheNamespace;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** With the second level cache, which is off unless a mapper asks for it. */
@Mapper
@CacheNamespace
public interface CachedFareMapper {
  @Select("select id, price, note from fare where id = #{id}")
  FareLine line(long id);

  @Update("update fare set note = #{note} where id = 2")
  int touchRow2(String note);
}
