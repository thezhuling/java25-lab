package lab.tx.check;

import com.zaxxer.hikari.HikariConfigMXBean;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.jdbc.DataSourceUnwrapper;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs inside modern, put there with loader.path and spring.main.sources. Calls the bean of the
 * exercise by reflection.
 */
public class ModernProbe implements ApplicationRunner {
  private final ApplicationContext context;

  public ModernProbe(ApplicationContext context) {
    this.context = context;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    System.out.println("R started");
    for (String line; (line = IO.readln()) != null; ) {
      String answer;
      try {
        answer = answer(line.split(" "));
      } catch (Exception | LinkageError e) {
        answer =
            "throws "
                + (e.getCause() == null ? e : e.getCause()).getClass().getSimpleName()
                + " "
                + e;
      }
      System.out.println("R " + answer.replaceAll("\\s+", " "));
    }
    System.exit(0); // otherwise the web server keeps modern alive
  }

  private String answer(String[] c) throws Exception {
    var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    return switch (c[0]) {
      case "fetch" ->
          String.valueOf(
              context.getEnvironment().getProperty("spring.datasource.connection-fetch"));
      case "empty" -> { // connections in use inside a transaction that has sent no SQL
        var pool =
            DataSourceUnwrapper.unwrap(
                context.getBean(DataSource.class),
                HikariConfigMXBean.class,
                HikariDataSource.class);
        yield "" + transaction.execute(s -> pool.getHikariPoolMXBean().getActiveConnections());
      }
      case "held" ->
          "%.0f"
              .formatted(
                  context
                      .getBean(MeterRegistry.class)
                      .get("hikaricp.connections.usage")
                      .timer()
                      .totalTime(TimeUnit.MILLISECONDS));
      case "refresh" -> "" + refresh(c[1]);
      case "refresh-in-tx" ->
          ""
              + transaction.execute(s -> {
                try {
                  return refresh(c[1]);
                } catch (Exception e) {
                  throw new IllegalStateException(e);
                }
              });
      default -> throw new IllegalArgumentException(c[0]);
    };
  }

  private Object refresh(String id) throws Exception {
    var type = Class.forName("lab.modern.QuoteRefresh");
    var method = type.getMethod("refresh", long.class);
    method.setAccessible(true);
    try {
      return method.invoke(context.getBean(type), Long.parseLong(id));
    } catch (InvocationTargetException e) {
      return "throws " + e.getCause().getClass().getSimpleName();
    }
  }
}
