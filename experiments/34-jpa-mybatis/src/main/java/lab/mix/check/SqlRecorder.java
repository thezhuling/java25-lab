package lab.mix.check;

import java.util.ArrayList;
import java.util.List;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Runs inside modern, Hibernate calls it for every statement. MybatisRecorder adds its own. */
public class SqlRecorder implements StatementInspector {
  static final List<String> SQL = new ArrayList<>();

  @Override
  public String inspect(String sql) {
    SQL.add("jpa " + sql.replaceFirst("(?s) .*", ""));
    return sql;
  }
}
