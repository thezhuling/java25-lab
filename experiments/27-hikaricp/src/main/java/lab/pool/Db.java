package lab.pool;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The database lesson_27 on the MySQL of bin/up. Nothing global is changed. */
class Db {
    static final String MYSQL = "jdbc:mysql://127.0.0.1:13306/", OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true";
    static final int SLEEP_MS = 50;
    /** Holds a connection, costs the database nothing. */
    static final String WAITING = "select sleep(0.05)";
    /** Reads every row of a table that fits into memory: only CPU. */
    static final String COMPUTING = "select route, count(*), avg(price), max(price) from offer group by route";

    static void create() throws SQLException {
        sql("drop database if exists lesson_27", "create database lesson_27 character set utf8mb4",
                "create table lesson_27.offer (id int primary key auto_increment, route int not null, price decimal(12,2) not null)",
                "set session cte_max_recursion_depth = 100000",
                "insert into lesson_27.offer (route, price) with recursive n (i) as (select 1 union all select i + 1 from n where i < 40000) select i % 50, 500 + i % 997 from n",
                "analyze table lesson_27.offer");
    }

    static void drop() throws SQLException { sql("drop database if exists lesson_27"); }

    static void sql(String... statements) throws SQLException {
        try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab"); var s = c.createStatement()) { for (var sql : statements) s.execute(sql); }
    }

    static String value(String query) throws SQLException {
        try (var c = DriverManager.getConnection(MYSQL + OPTIONS, "root", "lab"); var s = c.createStatement(); var r = s.executeQuery(query)) {
            r.next();
            return r.getString(1);
        }
    }

    /** Milliseconds of one query when nobody else asks: the median of 40, after 40 to warm up. */
    static double alone(String query) throws SQLException {
        var ms = new ArrayList<Double>();
        try (var c = DriverManager.getConnection(MYSQL + "lesson_27" + OPTIONS, "root", "lab"); var s = c.createStatement()) {
            for (int i = 0; i < 80; i++) {
                long t = System.nanoTime();
                try (var r = s.executeQuery(query)) { while (r.next()) { } }
                if (i >= 40) ms.add((System.nanoTime() - t) / 1e6);
            }
        }
        return Main.median(List.copyOf(ms));
    }
}
