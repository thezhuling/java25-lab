package variant;

import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import jakarta.persistence.EntityManager;
import java.util.List;
import lab.mix.data.Trace;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** PageHelper, with the code of Boot 2.7. */
@SpringBootApplication
public class Demo {
  @Mapper
  interface Fares {
    @Select("select id from fare order by id")
    List<Long> ids();
  }

  @Bean
  Trace trace() {
    return new Trace();
  }

  public static void main(String[] args) {
    try (var context = SpringApplication.run(Demo.class, args)) {
      var fares = context.getBean(Fares.class);
      PageHelper.startPage(1, 2);
      var page = new PageInfo<>(fares.ids());
      print("startPage(1, 2), then a mapper: " + page.getList() + " of " + page.getTotal());

      PageHelper.startPage(1, 2);
      var jpa =
          context
              .getBean(EntityManager.class)
              .createNativeQuery("select id from fare order by id")
              .getResultList();
      print("startPage(1, 2), then JPA: " + jpa);
      print("   the next mapper call, without startPage: " + List.copyOf(fares.ids()));
      print("   and one more: " + List.copyOf(fares.ids()));
    } catch (Throwable t) {
      while (t.getCause() != null) t = t.getCause();
      System.out.println("fails: " + t);
    }
  }

  static void print(String text) {
    System.out.println(text + " | " + String.join(" ; ", Trace.SQL));
    Trace.SQL.clear();
  }
}
