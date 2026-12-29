package lab.queries.data;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * Sits between Hibernate and the driver: which statements were executed, how many rows were read.
 */
@Component
public class Watch implements BeanPostProcessor {
  public static final List<String> SQL = new ArrayList<>();
  static final List<String> WARNINGS = new ArrayList<>();
  static int rows;

  private static final AppenderBase<ILoggingEvent> APPENDER =
      new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent e) {
          WARNINGS.add(e.getLevel() + " " + e.getFormattedMessage());
        }
      };

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    if (!(bean instanceof DataSource)) return bean;
    // every start of Boot resets the logging, so this belongs here
    var log = (Logger) LoggerFactory.getLogger("org.hibernate.orm.query");
    APPENDER.start();
    log.detachAppender(APPENDER);
    log.addAppender(APPENDER);
    log.setAdditive(false);
    log.setLevel(Level.WARN);
    return wrap(DataSource.class, bean, null);
  }

  @SuppressWarnings("unchecked")
  private static <T> T wrap(Class<T> type, Object target, String sql) {
    return (T)
        Proxy.newProxyInstance(
            Watch.class.getClassLoader(),
            new Class<?>[] {type},
            (_, method, args) -> {
              if (target instanceof PreparedStatement && method.getName().startsWith("execute"))
                SQL.add(sql);
              Object result;
              try {
                result = method.invoke(target, args);
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
              if (method.getName().equals("next") && Boolean.TRUE.equals(result)) rows++;
              if (method.getReturnType() == Connection.class)
                return wrap(Connection.class, result, null);
              if (method.getName().equals("prepareStatement"))
                return wrap(PreparedStatement.class, result, (String) args[0]);
              if (method.getName().equals("executeQuery"))
                return wrap(ResultSet.class, result, null);
              return result;
            });
  }

  /**
   * Prints the result, the number of statements and rows, and every different statement with how
   * often it was sent.
   */
  public static void show(String what, Callable<?> c) {
    SQL.clear();
    WARNINGS.clear();
    rows = 0;
    String out;
    try {
      out = String.valueOf(c.call());
    } catch (Exception e) {
      out = error(e);
    }
    System.out.printf("%n%s%n     -> %s%n     %d SQL, %d rows read%n", what, out, SQL.size(), rows);
    var counts = new LinkedHashMap<String, Integer>();
    SQL.forEach(s -> counts.merge(s, 1, Integer::sum));
    counts.forEach((s, n) -> System.out.println("     " + n + " x " + s));
    WARNINGS.stream().distinct().forEach(w -> System.out.println("     log: " + w));
  }

  public static String error(Throwable e) {
    var text = "throws " + line(e);
    Throwable root = e;
    while (root.getCause() != null) root = root.getCause();
    return root == e ? text : text + "\n        root cause " + line(root);
  }

  private static String line(Throwable e) {
    return e.getClass().getSimpleName()
        + ": "
        + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
  }
}
