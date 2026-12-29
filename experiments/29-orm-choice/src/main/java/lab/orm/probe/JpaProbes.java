package lab.orm.probe;

import java.math.BigDecimal;
import java.util.List;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jdbc.autoconfigure.DataJdbcRepositoriesAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;

public class JpaProbes {
  public interface JpqlRepository extends Repository<ProbeOffer, Long> {
    @Query("select o.fare from ProbeOffer o")
    List<BigDecimal> fares();
  }

  public interface NameRepository extends Repository<ProbeOffer, Long> {
    List<ProbeOffer> findByFare(BigDecimal fare);
  }

  public interface NativeRepository extends Repository<ProbeOffer, Long> {
    @NativeQuery("select fare from quote_offer")
    List<BigDecimal> fares();
  }

  public interface PlainRepository extends CrudRepository<ProbeOffer, Long> {}

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration(
      exclude = {DataJdbcRepositoriesAutoConfiguration.class, MybatisAutoConfiguration.class})
  @EntityScan(basePackageClasses = ProbeOffer.class)
  static class Base {}

  @Import(Base.class)
  @EnableJpaRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = JpqlRepository.class))
  public static class Jpql {}

  @Import(Base.class)
  @EnableJpaRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = NameRepository.class))
  public static class Name {}

  @Import(Base.class)
  @EnableJpaRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = NativeRepository.class))
  public static class Native {}

  @Import(Base.class)
  @EnableJpaRepositories(
      considerNestedRepositories = true,
      includeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = PlainRepository.class))
  public static class Plain {}
}
