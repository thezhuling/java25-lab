package lab.data;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** P9: reads a fare, then waits as if for a slow supplier, and reports how many connections are in use meanwhile. */
@RestController
@ConditionalOnWebApplication
class Waiting {
    private final Fares fares;
    private final FastFares fast;
    private final HikariDataSource pool;

    Waiting(Fares fares, FastFares fast, DataSource pool) {
        this.fares = fares;
        this.fast = fast;
        this.pool = (HikariDataSource) pool;
    }

    @GetMapping("/{which}/{id}")
    int find(@PathVariable String which, @PathVariable long id) throws Exception {
        var found = which.equals("fast") ? fast.findById(id) : fares.findById(id);
        Thread.sleep(200);
        return found.isPresent() ? pool.getHikariPoolMXBean().getActiveConnections() : -1;
    }
}
