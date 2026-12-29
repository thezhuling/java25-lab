package lab.bulk;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/** Spring Data JPA with hibernate.jdbc.batch_size=1000. */
class Jpa {
  interface FareRows extends JpaRepository<FareRow, Long> {}

  interface AssignedRows extends JpaRepository<Assigned, Long> {}

  /** The program chooses the id. */
  @Entity
  @Table(name = "fare_assigned")
  static class Assigned {
    @Id Long id;

    @Column(name = "flight_no")
    String flightNo;

    static Assigned of(long id) {
      var row = new Assigned();
      row.id = id;
      row.flightNo = "F" + id;
      return row;
    }
  }

  @Configuration
  @EnableJpaRepositories(considerNestedRepositories = true)
  static class Config {
    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
      var factory = new LocalContainerEntityManagerFactoryBean();
      factory.setDataSource(dataSource);
      factory.setPackagesToScan("lab.bulk");
      factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      factory.setJpaPropertyMap(Map.of("hibernate.jdbc.batch_size", "1000"));
      return factory;
    }

    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory factory) {
      return new JpaTransactionManager(factory);
    }
  }

  static AnnotationConfigApplicationContext start(DataSource dataSource) {
    var context = new AnnotationConfigApplicationContext();
    context.registerBean("dataSource", DataSource.class, () -> dataSource);
    context.register(Config.class);
    context.refresh();
    return context;
  }
}
