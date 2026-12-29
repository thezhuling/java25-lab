package lab.mix.data;

import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Collects the statements that are really prepared, a hit in a cache of MyBatis is not. */
@Intercepts(
    @Signature(
        type = StatementHandler.class,
        method = "prepare",
        args = {java.sql.Connection.class, Integer.class}))
public class Trace implements StatementInspector, Interceptor {
  public static final List<String> SQL = new ArrayList<>();

  @Override
  public String inspect(String sql) {
    SQL.add("jpa: " + sql);
    return sql;
  }

  @Override
  public Object intercept(Invocation call) throws Throwable {
    SQL.add(
        "mybatis: "
            + ((StatementHandler) call.getTarget())
                .getBoundSql()
                .getSql()
                .strip()
                .replaceAll("\\s+", " "));
    return call.proceed();
  }
}
