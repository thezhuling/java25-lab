package lab.data;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Remembers whether the last SQL came out of a generated AOT repository. */
public class Caller implements StatementInspector {
  static volatile boolean watch;
  static volatile String generated;

  @Override
  public String inspect(String sql) {
    if (watch)
      generated =
          StackWalker.getInstance()
              .walk(s ->
                  s.filter(f -> f.getClassName().contains("AotRepository"))
                      .map(f -> f.getClassName() + "." + f.getMethodName())
                      .findFirst()
                      .orElse("no generated class"));
    return sql;
  }
}
