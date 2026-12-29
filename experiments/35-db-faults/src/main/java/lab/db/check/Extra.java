package lab.db.check;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.sql.DataSource;
import org.springframework.boot.jdbc.DataSourceUnwrapper;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Some more endpoints for modern, put there with loader.path and spring.main.sources. They stand
 * for the code of colleagues. All of them are used all the time.
 */
@RestController
public class Extra {
  private final ApplicationContext context;
  private final Queue<Connection> borrowed = new ConcurrentLinkedQueue<>();
  private volatile int mode;

  public Extra(ApplicationContext context) {
    this.context = context;
  }

  /** Not used by the load, only by the check itself. */
  @GetMapping("/extra/mode/{mode}")
  public String mode(@PathVariable int mode) throws Exception {
    this.mode = mode;
    if (mode == 0) for (Connection c; (c = borrowed.poll()) != null; ) c.close();
    return "ok";
  }

  /** Below the lazy proxy, if there is one: a pool that hands out real connections. */
  private DataSource pool() {
    var source = context.getBean(DataSource.class);
    var pool = DataSourceUnwrapper.unwrap(source, HikariDataSource.class);
    return pool == null ? source : pool;
  }

  @GetMapping("/extra/report")
  public String report() throws Exception {
    var c = pool().getConnection();
    try (var s = c.createStatement()) {
      s.execute("select count(*) from quote_offer where quote_id = 1");
    }
    if (mode == 1) borrowed.add(c);
    else c.close();
    return "ok";
  }

  /** A transaction of two statements with something else in between. */
  @GetMapping("/extra/confirm")
  public String confirm(@RequestParam(defaultValue = "0") long ms) {
    sql("select count(*) from quote_offer where quote_id = 1", mode == 2 ? 1000 : ms, 2);
    return "ok";
  }

  @GetMapping("/extra/edit/{id}")
  public String edit(@PathVariable long id) {
    sql("update quote_offer set baggage = '20kg' where id = " + id, 0, 1);
    return "ok";
  }

  /** Many short statements in one long transaction, like an import. */
  @GetMapping("/extra/batch")
  public String batch() {
    sql("select count(*) from quote_offer where quote_id = 1", 500, 13);
    return "ok";
  }

  private void sql(String sql, long pause, int times) {
    var em = context.getBean(jakarta.persistence.EntityManager.class);
    new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .executeWithoutResult(s -> {
          for (int i = 0; i < times; i++) {
            if (i > 0) sleep(pause);
            var q = em.createNativeQuery(sql);
            if (sql.startsWith("update")) q.executeUpdate();
            else q.getSingleResult();
          }
        });
  }

  private static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
