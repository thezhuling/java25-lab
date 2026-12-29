package lab.mix.check;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Runs inside modern, and is only loaded when modern has MyBatis. */
@Intercepts(
    @Signature(
        type = StatementHandler.class,
        method = "prepare",
        args = {java.sql.Connection.class, Integer.class}))
public class MybatisRecorder implements Interceptor {
  static String lastSql = "";

  static void install(ApplicationContext context) {
    context
        .getBean(SqlSessionFactory.class)
        .getConfiguration()
        .addInterceptor(new MybatisRecorder());
  }

  /** The SQL of a mapper method, spaces and case do not matter. */
  static String sql(ApplicationContext context, String id) {
    return context
        .getBean(SqlSessionFactory.class)
        .getConfiguration()
        .getMappedStatement(id)
        .getBoundSql(1L)
        .getSql();
  }

  @Override
  public Object intercept(Invocation call) throws Throwable {
    lastSql = ((StatementHandler) call.getTarget()).getBoundSql().getSql();
    SqlRecorder.SQL.add(
        "mybatis "
            + lastSql.strip().replaceFirst("(?s)\\s.*", "").toLowerCase()
            + (TransactionSynchronizationManager.isActualTransactionActive() ? "" : " NO TX"));
    return call.proceed();
  }
}
