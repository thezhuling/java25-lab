package lab.orm.probe;

import java.math.BigDecimal;
import java.util.List;
import lab.orm.model.Hit;
import lab.orm.model.Rule;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jdbc.repository.config.EnableJdbcRepositories;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;

public class DataJdbcProbes {
  public interface SqlRepository extends Repository<Hit, Long> {
    @Query("select fare from quote_offer")
    List<BigDecimal> fares();
  }

  public interface NameRepository extends Repository<Hit, Long> {
    List<Hit> findByFare(BigDecimal fare);
  }

  public interface PlainRepository extends CrudRepository<Rule, Long> {}

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration(
      exclude = {
        HibernateJpaAutoConfiguration.class,
        DataJpaRepositoriesAutoConfiguration.class,
        MybatisAutoConfiguration.class
      })
  static class Base {}

  @Import(Base.class)
  @EnableJdbcRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = SqlRepository.class))
  public static class Sql {}

  @Import(Base.class)
  @EnableJdbcRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = NameRepository.class))
  public static class Name {}

  @Import(Base.class)
  @EnableJdbcRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = PlainRepository.class))
  public static class Plain {}
}
