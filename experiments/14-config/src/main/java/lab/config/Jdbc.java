package lab.config;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Arrays;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class Jdbc {
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration(DataSourceAutoConfiguration.class)
  static class Nothing {}

  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration(DataSourceAutoConfiguration.class)
  static class OwnDetails {
    @Bean
    JdbcConnectionDetails details() {
      return new JdbcConnectionDetails() {
        public String getJdbcUrl() {
          return "jdbc:h2:mem:from-details";
        }

        public String getUsername() {
          return "details";
        }

        public String getPassword() {
          return "details";
        }
      };
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(OwnDetails.class)
  static class OwnDetailsAndDataSource {
    @Bean
    DataSource dataSource() {
      return DataSourceBuilder.create()
          .type(HikariDataSource.class)
          .url("jdbc:h2:mem:from-own-bean")
          .username("own")
          .password("own")
          .build();
    }
  }

  static void run(String... args) throws Exception {
    var config = Class.forName(Jdbc.class.getName() + "$" + args[0]);
    var properties =
        Stream.concat(
                Stream.of(
                    "--spring.datasource.url=jdbc:h2:mem:from-properties",
                    "--spring.datasource.username=properties",
                    "--spring.datasource.hikari.maximum-pool-size=3"),
                Arrays.stream(args).skip(1))
            .toArray(String[]::new);
    try (var context = PropertiesApp.application(config).run(properties)) {
      var dataSource = context.getBean(DataSource.class);
      try (var c = dataSource.getConnection()) {
        System.out.printf(
            "R connected to %s as %s, maximum-pool-size %d, spring.datasource.url is still %s%n",
            c.getMetaData().getURL(),
            c.getMetaData().getUserName(),
            dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize(),
            context.getEnvironment().getProperty("spring.datasource.url"));
      }
    }
  }
}
