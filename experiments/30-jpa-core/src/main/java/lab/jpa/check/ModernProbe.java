package lab.jpa.check;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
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
        answer = "throws " + (e.getCause() == null ? e : e.getCause());
      }
      System.out.println("R " + answer.replaceAll("\\s+", " "));
    }
    System.exit(0); // otherwise the web server keeps modern alive
  }

  /**
   * "tx patch 1 850 -" calls patch(1, 850, null) in a transaction of the caller, "alone ..."
   * without one.
   */
  private String answer(String[] c) throws Exception {
    SqlRecorder.SQL.clear();
    if (c[0].equals("alone")) return call(c) + " | " + kinds(0);
    var end = new int[1];
    var result =
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
            .execute(_ -> {
              String r;
              try {
                r = call(c);
              } catch (Exception e) {
                throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
              }
              end[0] = SqlRecorder.SQL.size();
              return r;
            });
    return result + " | " + kinds(0, end[0]) + " | commit " + kinds(end[0]);
  }

  private String call(String[] c) throws Exception {
    var type = Class.forName("lab.modern.store.OfferEdits");
    var bean = context.getBean(type);
    Method method =
        c[1].equals("patch")
            ? type.getDeclaredMethod("patch", long.class, BigDecimal.class, String.class)
            : type.getDeclaredMethod("previewDiscount", long.class, BigDecimal.class);
    method.setAccessible(true);
    if (!java.lang.reflect.Modifier.isPublic(method.getModifiers()) && AopUtils.isAopProxy(bean))
      throw new IllegalStateException("make " + c[1] + " public");
    try {
      return String.valueOf(
          c[1].equals("patch")
              ? method.invoke(
                  bean,
                  Long.parseLong(c[2]),
                  c[3].equals("-") ? null : new BigDecimal(c[3]),
                  c[4].equals("-") ? null : c[4])
              : method.invoke(bean, Long.parseLong(c[2]), new BigDecimal(c[3])));
    } catch (InvocationTargetException e) {
      throw new IllegalStateException(e.getCause());
    }
  }

  private static String kinds(int from) {
    return kinds(from, SqlRecorder.SQL.size());
  }

  private static String kinds(int from, int to) {
    return SqlRecorder.SQL.subList(from, to).stream()
        .map(s -> s.replaceFirst("(?s) .*", ""))
        .toList()
        .toString();
  }
}
