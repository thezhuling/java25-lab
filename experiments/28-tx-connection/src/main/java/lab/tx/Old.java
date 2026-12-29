package lab.tx;

import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Optional: Boot 2.7.18 with JDBC transactions, lazy by hand. A BeanPostProcessor keeps the
 * auto-configured pool and its settings.
 */
@EnableAutoConfiguration
public class Old {
  static class Wrap implements BeanPostProcessor {
    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
      return bean instanceof HikariDataSource pool ? new LazyConnectionDataSourceProxy(pool) : bean;
    }
  }

  public static void main(String[] args) throws Exception {
    boolean wrap = args[0].equals("wrapped");
    var app = new SpringApplication(Old.class);
    if (wrap) app.addInitializers(c -> ((GenericApplicationContext) c).registerBean(Wrap.class));
    try (var context = app.run(List.of(args).subList(1, args.length).toArray(String[]::new))) {
      var source = context.getBean(DataSource.class);
      var pool =
          source instanceof LazyConnectionDataSourceProxy lazy
              ? (HikariDataSource) lazy.getTargetDataSource()
              : (HikariDataSource) source;
      var jdbc = context.getBean(JdbcTemplate.class);
      jdbc.queryForObject("select count(*) from fare", Long.class);
      var out = new int[2];
      new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
          .executeWithoutResult(s -> {
            out[0] = pool.getHikariPoolMXBean().getActiveConnections();
            jdbc.queryForObject("select price from fare where id = 1", java.math.BigDecimal.class);
            out[1] = pool.getHikariPoolMXBean().getActiveConnections();
          });
      System.out.printf(
          "P9 Boot %s, %-37s in use before the SQL %d, after it %d%n",
          SpringBootVersion.getVersion(),
          wrap ? "LazyConnectionDataSourceProxy by hand," : "only connection-fetch=lazy,",
          out[0],
          out[1]);
    }
  }
}
