package variant;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.handlers.Jackson3TypeHandler;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Map;
import java.util.function.Supplier;
import lab.mix.data.Trace;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** MyBatis-Plus with its starter for Boot 4. */
@SpringBootApplication
public class Demo {
  @TableName("fare")
  public static class Fare {
    public Long id;
    public String route;

    public Long getId() {
      return id;
    }
  }

  @TableName(value = "extra", autoResultMap = true)
  public static class New {
    public Long id;

    @TableField(typeHandler = Jackson3TypeHandler.class)
    public Map<String, Object> extra;
  }

  @TableName(value = "extra", autoResultMap = true)
  public static class Old {
    public Long id;

    @TableField(typeHandler = JacksonTypeHandler.class)
    public Map<String, Object> extra;
  }

  @Mapper
  interface Fares extends BaseMapper<Fare> {}

  @Mapper
  interface News extends BaseMapper<New> {}

  /** Not found by the scan, the program adds it at the end: with it Boot does not start here. */
  interface Olds extends BaseMapper<Old> {}

  @Bean
  Trace trace() {
    return new Trace();
  }

  @Bean
  MybatisPlusInterceptor plus() {
    var plus = new MybatisPlusInterceptor();
    plus.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
    return plus;
  }

  public static void main(String[] args) {
    try (var context = SpringApplication.run(Demo.class, args)) {
      show(
          "selectPage(1, 2)",
          () -> {
            var page = context.getBean(Fares.class).selectPage(new Page<Fare>(1, 2), null);
            return page.getRecords().stream().map(Fare::getId).toList() + " of " + page.getTotal();
          });
      show("Jackson3TypeHandler", () -> context.getBean(News.class).selectById(2L).extra);
      var session = context.getBean(SqlSessionTemplate.class);
      show(
          "JacksonTypeHandler, the one for Jackson 2",
          () -> {
            session.getConfiguration().addMapper(Olds.class);
            return session.getMapper(Olds.class).selectById(2L).extra;
          });
    } catch (Throwable t) {
      System.out.println("fails: " + root(t));
    }
  }

  static void show(String what, Supplier<?> code) {
    String result;
    try {
      result = String.valueOf(code.get());
    } catch (Throwable t) {
      result = "throws " + root(t);
    }
    System.out.println(what + ": " + result + " | " + String.join(" ; ", Trace.SQL));
    Trace.SQL.clear();
  }

  static Throwable root(Throwable t) {
    while (t.getCause() != null) t = t.getCause();
    return t;
  }
}
