package lab.jpa.check;

import java.util.ArrayList;
import java.util.List;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Runs inside modern, Hibernate calls it for every statement. */
public class SqlRecorder implements StatementInspector {
    static final List<String> SQL = new ArrayList<>();

    @Override
    public String inspect(String sql) {
        SQL.add(sql);
        return sql;
    }
}
