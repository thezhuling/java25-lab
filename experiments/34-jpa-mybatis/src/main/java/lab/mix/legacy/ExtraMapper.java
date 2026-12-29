package lab.mix.legacy;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ExtraMapper {
  record Row(Extra extra) {}

  @Insert(
      "insert into extra(id, extra) values (#{id},"
          + " #{extra,typeHandler=lab.mix.legacy.ExtraHandler})")
  void insert(@Param("id") long id, @Param("extra") Extra extra);

  @Select("select extra from extra where id = #{id}")
  @Result(column = "extra", property = "extra", typeHandler = ExtraHandler.class)
  Holder find(long id);

  @lombok.Data
  class Holder {
    private Extra extra;
  }
}
