package lab.tx;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Sits directly on the pool, below the lazy proxy. The usage metric of HikariCP only knows whole
 * milliseconds.
 */
class Stopwatch extends DelegatingDataSource {
  final LongAdder borrowed = new LongAdder(), waited = new LongAdder(), held = new LongAdder();
  final AtomicInteger out = new AtomicInteger(), peak = new AtomicInteger();

  Stopwatch(DataSource pool) {
    super(pool);
  }

  @Override
  public Connection getConnection() throws SQLException {
    long asked = System.nanoTime();
    var real = super.getConnection();
    long got = System.nanoTime();
    waited.add(got - asked);
    borrowed.increment();
    peak.accumulateAndGet(out.incrementAndGet(), Math::max);
    var open = new AtomicBoolean(true);
    return (Connection)
        Proxy.newProxyInstance(
            Stopwatch.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, args) -> {
              boolean last = method.getName().equals("close") && open.compareAndSet(true, false);
              if (last) out.decrementAndGet(); // before the pool can give it to the next one
              try {
                return method.invoke(real, args);
              } catch (InvocationTargetException e) {
                throw e.getCause();
              } finally {
                if (last) held.add(System.nanoTime() - got);
              }
            });
  }

  void reset() {
    borrowed.reset();
    waited.reset();
    held.reset();
    peak.set(out.get());
  }

  double meanHeldMs() {
    return borrowed.sum() == 0 ? 0 : held.sum() / 1e6 / borrowed.sum();
  }

  double meanWaitedMs() {
    return borrowed.sum() == 0 ? 0 : waited.sum() / 1e6 / borrowed.sum();
  }
}
