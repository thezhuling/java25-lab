package variant;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/** The MyBatis starter of Boot 2.7 on Boot 4. */
@SpringBootApplication
public class Demo {
  @Mapper
  interface Fares {
    @Select("select count(*) from fare")
    int count();
  }

  /** Many old projects make their own DataSource. */
  @Bean
  @ConditionalOnProperty("own")
  HikariDataSource own(@Value("${spring.datasource.url}") String url) {
    var pool = new HikariDataSource();
    pool.setJdbcUrl(url);
    pool.setUsername("root");
    pool.setPassword("lab");
    return pool;
  }

  public static void main(String[] args) {
    try (var context = SpringApplication.run(Demo.class, args)) {
      System.out.println(
          "DataSource of Boot: starts, mappers found: "
              + context.getBeanNamesForType(Fares.class).length);
      ConditionEvaluationReport.get(context.getBeanFactory())
          .getConditionAndOutcomesBySource()
          .get("org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration")
          .forEach(c -> {
            if (!c.getOutcome().isMatch()) System.out.println("   " + c.getOutcome().getMessage());
          });
    }
    try (var context = SpringApplication.run(Demo.class, args[0], "--own=true")) {
      System.out.println("own DataSource: " + context.getBean(Fares.class).count() + " rows");
    } catch (Throwable t) {
      while (t.getCause() != null) t = t.getCause();
      System.out.println("own DataSource: does not start: " + t);
    }
  }
}
