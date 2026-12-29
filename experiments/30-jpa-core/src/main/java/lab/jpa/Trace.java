package lab.jpa;

import java.util.ArrayList;
import java.util.List;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Hibernate calls this for every statement, just before preparing it. */
public class Trace implements StatementInspector {
  static final List<String> SQL = new ArrayList<>();
  static List<String> stackOfNextUpdate;

  @Override
  public String inspect(String sql) {
    SQL.add(sql);
    if (stackOfNextUpdate != null && stackOfNextUpdate.isEmpty() && sql.startsWith("update"))
      StackWalker.getInstance()
          .forEach(f -> {
            if (f.getClassName()
                    .matches("org\\.(hibernate|springframework\\.(orm|transaction))\\..*")
                && !f.getMethodName().contains("$"))
              stackOfNextUpdate.add(
                  f.getClassName().replaceAll(".*\\.", "")
                      + "."
                      + f.getMethodName()
                      + ":"
                      + f.getLineNumber());
          });
    return sql;
  }
}
