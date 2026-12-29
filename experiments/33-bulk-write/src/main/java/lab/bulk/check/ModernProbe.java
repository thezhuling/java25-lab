package lab.bulk.check;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs inside modern, put there with loader.path and spring.main.sources. Uses the classes of the
 * exercise by reflection.
 */
public class ModernProbe implements ApplicationRunner {
  private static final LocalDateTime DEPART = LocalDateTime.of(2031, 7, 1, 8, 30);
  private static final Date VALID_UNTIL = new Date(1_940_000_000_000L);

  private final ApplicationContext context;

  public ModernProbe(ApplicationContext context) {
    this.context = context;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    System.out.println("R started");
    for (String line; (line = IO.readln()) != null; ) {
      String answer;
      try {
        answer = answer(line.split(" "));
      } catch (Exception | LinkageError e) {
        answer = "throws " + (e instanceof InvocationTargetException ? e.getCause() : e);
      }
      System.out.println("R " + answer.replaceAll("\\s+", " "));
    }
    System.exit(0); // otherwise the web server keeps modern alive
  }

  /** "import lines bad skip", or "tx ..." to call it inside a transaction. bad = -1: none. */
  private String answer(String[] c) throws Exception {
    if (c[0].equals("save")) return save();
    var bean = context.getBean(Class.forName("lab.modern.store.OfferImport"));
    var method =
        Class.forName("lab.modern.store.OfferImport")
            .getMethod("importAll", Iterator.class, long.class);
    int lines = Integer.parseInt(c[1]), bad = Integer.parseInt(c[2]);
    long skip = Long.parseLong(c[3]);
    try (var db =
            DriverManager.getConnection(
                context.getEnvironment().getProperty("spring.datasource.url"), "root", "lab");
        var source = new Source(context, db, lines, bad, skip)) {
      String outcome;
      try {
        Object result =
            c[0].equals("tx")
                ? new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .execute(_ -> {
                      try {
                        return method.invoke(bean, source, skip);
                      } catch (InvocationTargetException e) {
                        throw (RuntimeException) e.getCause();
                      } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                      }
                    })
                : method.invoke(bean, source, skip);
        outcome = "returned " + result;
      } catch (InvocationTargetException e) {
        outcome = describe(e.getCause());
      } catch (RuntimeException e) {
        outcome = describe(e);
      }
      return "%s | %d read | %d ahead | %d of the first 1000 | %s"
          .formatted(
              outcome, source.read, source.ahead, source.alive, source.busy + " connections");
    }
  }

  private static String describe(Throwable e) throws Exception {
    String name = e.getClass().getSimpleName();
    if (!name.equals("OfferImportException"))
      return name.equals("IllegalTransactionStateException") ? name : e.toString();
    if (e.getCause() == null) return name + " without a cause";
    return name + " " + e.getClass().getMethod("committed").invoke(e);
  }

  /** One quote through the existing code, to compare the times with. */
  private String save() throws Exception {
    var type = Class.forName("lab.modern.model.Quote");
    var offer = offer(0, false);
    var quote =
        create(
            type,
            Map.of(
                "from",
                "HKG",
                "to",
                "SIN",
                "departDate",
                LocalDate.of(2031, 7, 1),
                "adults",
                1,
                "cheapest",
                offer,
                "offers",
                List.of(offer)));
    var store = context.getBean(Class.forName("lab.modern.store.QuoteStore"));
    Class.forName("lab.modern.store.QuoteStore").getMethod("save", type).invoke(store, quote);
    return "saved";
  }

  private static Object offer(int i, boolean bad) throws Exception {
    var values = new java.util.HashMap<String, Object>();
    values.put("supplier", "alpha");
    values.put("flightNo", "F" + i);
    values.put("carrier", bad ? "x".repeat(65) : "Cathay"); // the column has 64 characters
    values.put("cabin", "ECONOMY");
    values.put("price", BigDecimal.valueOf(100 + i % 1000));
    values.put("currency", "CNY");
    values.put("baggage", i % 2 == 0 ? "20kg" : null);
    values.put("departAt", DEPART);
    values.put("validUntil", VALID_UNTIL);
    return create(Class.forName("lab.modern.model.Offer"), values);
  }

  /** Calls the canonical constructor; what is not in the map becomes null. */
  private static Object create(Class<?> type, Map<String, Object> values) throws Exception {
    var components = type.getRecordComponents();
    var types = Arrays.stream(components).map(c -> c.getType()).toArray(Class<?>[]::new);
    var arguments = Arrays.stream(components).map(c -> values.get(c.getName())).toArray();
    var constructor = type.getDeclaredConstructor(types);
    constructor.setAccessible(true);
    return constructor.newInstance(arguments);
  }

  /** Makes each line when it is asked for and watches the importer from there. */
  static class Source implements Iterator<Object>, AutoCloseable {
    private final ApplicationContext context;
    private final Connection db;
    private final int lines, bad;
    private final long skip, before;
    private final List<WeakReference<Object>> first = new ArrayList<>();
    int read, busy;
    long ahead, alive = -1;

    Source(ApplicationContext context, Connection db, int lines, int bad, long skip)
        throws SQLException {
      this.context = context;
      this.db = db;
      this.lines = lines;
      this.bad = bad;
      this.skip = skip;
      before = rows();
    }

    @Override
    public boolean hasNext() {
      return read < lines;
    }

    @Override
    public Object next() {
      if (!hasNext()) throw new NoSuchElementException();
      try {
        int i = read++;
        if (i % 500 == 499 || i == lines - 1) {
          ahead = Math.max(ahead, read - skip - (rows() - before));
          busy = Math.max(busy, busy());
        }
        if (i == lines - 1) {
          System.gc();
          alive = first.stream().filter(r -> r.get() != null).count();
        }
        var line =
            create(
                Class.forName("lab.modern.store.OfferLine"),
                Map.of("quoteId", 7L, "offer", offer(i, i == bad)));
        if (i < 1000) first.add(new WeakReference<>(line));
        return line;
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    /** What others can see, so only what is committed. */
    private long rows() throws SQLException {
      try (var s = db.createStatement();
          var r = s.executeQuery("select count(*) from quote_offer")) {
        r.next();
        return r.getLong(1);
      }
    }

    private int busy() throws Exception {
      var registry = context.getBean(Class.forName("io.micrometer.core.instrument.MeterRegistry"));
      for (var meter : (List<?>) registry.getClass().getMethod("getMeters").invoke(registry)) {
        var id = meter.getClass().getMethod("getId");
        id.setAccessible(true);
        var name = id.invoke(meter);
        if (name.getClass()
            .getMethod("getName")
            .invoke(name)
            .equals("hikaricp.connections.active")) {
          var value = meter.getClass().getMethod("value");
          value.setAccessible(true);
          return ((Double) value.invoke(meter)).intValue();
        }
      }
      throw new IllegalStateException("no metric hikaricp.connections.active");
    }

    @Override
    public void close() {}
  }
}
