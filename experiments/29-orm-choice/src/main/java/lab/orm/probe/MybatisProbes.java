package lab.orm.probe;

import java.math.BigDecimal;
import java.util.List;
import lab.orm.model.Rule;
import lab.orm.mybatis.MybatisApp;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.mybatis.spring.annotation.MapperScan;

public class MybatisProbes {
  public interface ColumnMapper {
    @Select("select fare from quote_offer")
    List<BigDecimal> fares();

    @Insert(
        "insert into markup_rule (supplier, carrier, markup, active) values (#{supplier},"
            + " #{carrier}, #{markup}, #{active})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Rule rule);
  }

  @MapperScan(basePackageClasses = {MybatisApp.class, MybatisProbes.class})
  public static class Column {}
}
