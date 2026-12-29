package lab.tx;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/** The application of the child JVMs. Boot configures the pool, the lazy proxy, JPA and its transaction manager. */
@SpringBootApplication
public class App {
    /** Stands for a remote call: the thread waits and needs no connection. */
    static void remote(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { throw new IllegalStateException(e); }
    }

    /** Runs before the one of Boot, which has order 0, so the stopwatch ends up below the lazy proxy. */
    static class Below implements BeanPostProcessor, Ordered {
        @Override public int getOrder() { return -1; }
        @Override public Object postProcessAfterInitialization(Object bean, String name) { return bean instanceof HikariDataSource pool ? new Stopwatch(pool) : bean; }
    }

    @Bean static Below below() { return new Below(); }

    @Entity(name = "fare") static class Fare { @Id Long id; BigDecimal price; }
    @Entity(name = "auto_id") static class AutoId { @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id; String note; }
    @Entity(name = "given_id") static class GivenId { @Id Long id; String note; }

    @Service
    static class Quotes {
        @PersistenceContext EntityManager em;

        @Transactional
        public void remoteThenSql(Runnable remote) {
            remote.run();
            em.find(Fare.class, 1L);
        }
    }

    /** Both transaction managers on the same data source, so that one word changes between two runs. */
    static class Lab implements AutoCloseable {
        final ConfigurableApplicationContext context;
        final Stopwatch watch;
        final HikariDataSource pool;
        final EntityManager em;
        final JdbcTemplate jdbc;
        final PlatformTransactionManager jpaManager;
        final JdbcTransactionManager jdbcManager;

        Lab(String... options) throws Exception {
            context = SpringApplication.run(App.class, options);
            var source = context.getBean("dataSource", javax.sql.DataSource.class);
            watch = source.unwrap(Stopwatch.class);
            pool = (HikariDataSource) watch.getTargetDataSource();
            em = context.getBean(EntityManager.class);
            jdbc = context.getBean(JdbcTemplate.class);
            jpaManager = context.getBean(PlatformTransactionManager.class);
            jdbcManager = new JdbcTransactionManager(source);
            while (pool.getHikariPoolMXBean().getTotalConnections() < pool.getMaximumPoolSize()) Thread.sleep(20);
        }

        PlatformTransactionManager manager(String kind) { return kind.equals("jdbc") ? jdbcManager : jpaManager; }

        void sql(String kind, long id) {
            if (kind.equals("jpa")) em.find(Fare.class, id);
            else if (kind.equals("repository")) context.getBean(Fares.class).findById(id);
            else jdbc.queryForObject("select price from fare where id = ?", BigDecimal.class, id);
        }

        @Override public void close() { context.close(); }
    }
}
