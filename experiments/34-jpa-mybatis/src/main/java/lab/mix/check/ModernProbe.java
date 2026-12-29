package lab.mix.check;

import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs inside modern, put there with loader.path and spring.main.sources. Calls the classes of the
 * exercise by reflection, so it also starts when they are missing.
 */
public class ModernProbe implements ApplicationRunner {
  private final ApplicationContext context;

  public ModernProbe(ApplicationContext context) {
    this.context = context;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    String missing = "";
    try {
      MybatisRecorder.install(context);
    } catch (Exception | LinkageError e) {
      missing = ", without MyBatis: " + e.getClass().getSimpleName();
    }
    System.out.println(
        "R started on " + context.getEnvironment().getProperty("local.server.port") + missing);
    for (String line; (line = IO.readln()) != null; ) {
      String answer;
      try {
        answer = answer(line);
      } catch (Exception | LinkageError e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        answer = "throws " + t;
      }
      System.out.println("R " + answer.replaceAll("\\s+", " "));
    }
    System.exit(0); // otherwise the web server keeps modern alive
  }

  /**
   * "sql" asks for the SQL of the mapper. "alone STEP" runs one step without a transaction, "tx
   * STEP, STEP" all steps in one, "rollback STEP, STEP" throws at the end.
   */
  private String answer(String line) throws Exception {
    if (line.equals("sql"))
      return MybatisRecorder.sql(context, "lab.modern.legacy.QuoteMapper.findOffers");
    int space = line.indexOf(' ');
    var kind = line.substring(0, space);
    var steps = line.substring(space + 1).split(", ");
    SqlRecorder.SQL.clear();
    if (kind.equals("alone")) return step(steps[0]);
    var answers = new ArrayList<String>();
    try {
      new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
          .executeWithoutResult(_ -> {
            try {
              for (var s : steps) answers.add(step(s));
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
            if (kind.equals("rollback")) throw new ArithmeticException();
          });
    } catch (ArithmeticException e) {
      /* wanted */
    }
    return String.join(" / ", answers);
  }

  private String step(String step) throws Exception {
    var c = step.split(" ");
    int from = SqlRecorder.SQL.size();
    String result =
        switch (c[0]) {
          case "change" -> change(c);
          case "patch" -> {
            var type = Class.forName("lab.modern.store.OfferEdits");
            yield ""
                + call(
                    type,
                    context.getBean(type),
                    "patch",
                    new Class<?>[] {long.class, BigDecimal.class, String.class},
                    Long.parseLong(c[1]),
                    price(c[2]),
                    text(c[3]));
          }
          case "mapper" -> {
            var type = Class.forName("lab.modern.legacy.QuoteMapper");
            yield offers(
                call(type, context.getBean(type), "findOffers", new Class<?>[] {long.class}, 1L));
          }
          // same connection, no cache, and it does not make JPA flush
          case "mysql" ->
              context
                  .getBean(JdbcClient.class)
                  .sql("select concat(price, ' ', coalesce(baggage, '-')) from quote_offer")
                  .query(String.class)
                  .list()
                  .toString();
          default -> throw new IllegalArgumentException(step);
        };
    boolean sql = c[c.length - 1].equals("+sql");
    return result + (sql ? " " + SqlRecorder.SQL.subList(from, SqlRecorder.SQL.size()) : "");
  }

  private String change(String[] c) throws Exception {
    var type = Class.forName("lab.modern.legacy.OfferChanges");
    var change =
        call(
            type,
            context.getBean(type),
            "change",
            new Class<?>[] {long.class, long.class, BigDecimal.class, String.class},
            Long.parseLong(c[1]),
            Long.parseLong(c[2]),
            price(c[3]),
            text(c[4]));
    return offers(call(change.getClass(), change, "before", new Class<?>[0]))
        + " -> "
        + offers(call(change.getClass(), change, "after", new Class<?>[0]));
  }

  private static Object call(
      Class<?> type, Object bean, String name, Class<?>[] parameters, Object... arguments)
      throws Exception {
    var method = type.getDeclaredMethod(name, parameters);
    if (!java.lang.reflect.Modifier.isPublic(method.getModifiers()))
      throw new IllegalStateException("make " + name + " public");
    method.setAccessible(true);
    try {
      return method.invoke(bean, arguments);
    } catch (InvocationTargetException e) {
      throw new IllegalStateException(e.getCause());
    }
  }

  /** The price and the baggage of every offer. */
  private static String offers(Object list) throws Exception {
    var texts = new ArrayList<String>();
    for (var o : (List<?>) list) {
      var price = call(o.getClass(), o, "price", new Class<?>[0]);
      var baggage = call(o.getClass(), o, "baggage", new Class<?>[0]);
      texts.add(price + " " + (baggage == null ? "-" : baggage));
    }
    return texts.toString();
  }

  private static BigDecimal price(String s) {
    return s.equals("-") ? null : new BigDecimal(s);
  }

  private static String text(String s) {
    return s.equals("-") ? null : s;
  }
}
