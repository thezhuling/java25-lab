package lab.compare;

import java.util.ArrayList;
import java.util.List;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Remembers the SQL while a list is set. */
public class Sql implements StatementInspector {
    static volatile List<String> seen;

    static List<String> during(Runnable work) {
        var list = new ArrayList<String>();
        seen = list;
        try { work.run(); } finally { seen = null; }
        return list;
    }

    @Override
    public String inspect(String sql) {
        var list = seen;
        if (list != null) list.add(sql);
        return sql;
    }
}
