package lab.compare;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.hibernate.Session;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.SpringVersion;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * One variant in one JVM, compiled and run once with Boot 3.5 and once with Boot 4.0. One command
 * per line, one answer "R ..." each.
 */
public class Compare {
  static final int ROWS = 10_000;
  static final String[] CARRIERS = {"CX", "SQ", "TG", "KA", "MH", "GA", "VN", "PR"},
      FROM = {"HKG", "SZX", "CAN", "PVG", "PEK"},
      TO = {"SIN", "BKK", "KUL", "CGK"};
  static final LocalDate DAY = LocalDate.of(2031, 1, 1);

  final Queries queries;
  final DataSource pool;
  final SessionFactoryImplementor factory;
  static long sink;

  Compare(ConfigurableApplicationContext context, String variant) {
    Class<? extends Queries> type =
        switch (variant) {
          case "derived" -> Derived.class;
          case "jpql" -> Jpql.class;
          default -> Criteria.class;
        };
    queries = context.getBean(type);
    pool = context.getBean(DataSource.class);
    factory = context.getBean(EntityManagerFactory.class).unwrap(SessionFactoryImplementor.class);
  }

  /** args: derived, jpql or criteria; then Spring properties */
  public static void main(String[] args) throws Exception {
    var app = new SpringApplication(App.class);
    app.setDefaultProperties(
        Map.of(
            "spring.main.banner-mode",
            "off",
            "logging.level.root",
            "error",
            "spring.jpa.hibernate.ddl-auto",
            "none",
            "spring.jpa.properties.hibernate.session_factory.statement_inspector",
            Sql.class.getName()));
    try (var context = app.run(args)) {
      var child = new Compare(context, args[0]);
      System.out.println("R ready");
      for (var in = new Scanner(System.in); in.hasNextLine(); )
        System.out.println("R " + child.answer(in.nextLine().split(" ")));
    }
  }

  Object answer(String[] c) throws Exception {
    return switch (c[0]) {
      case "versions" -> versions();
      case "seed" -> seed();
      case "results" -> results();
      case "sql" -> String.join(" | ", Sql.during(this::fixed));
      case "cache" -> cache(Integer.parseInt(c[1]));
      case "time" -> time(Integer.parseInt(c[1]));
      case "warm" -> warm(Integer.parseInt(c[1]), Integer.parseInt(c[2]));
      case "bytes" -> bytes(Integer.parseInt(c[1]));
      default -> throw new IllegalArgumentException(c[0]);
    };
  }

  /** The jars that are really loaded. */
  String versions() throws Exception {
    var classes =
        Stream.of(
            SpringApplication.class,
            SpringVersion.class,
            JpaRepository.class,
            Session.class,
            EntityManagerFactory.class,
            HikariDataSource.class,
            Class.forName("org.h2.Driver"),
            Class.forName("com.mysql.cj.jdbc.Driver"));
    return "JDK "
        + Runtime.version().feature()
        + ", "
        + classes
            .map(k ->
                Path.of(k.getProtectionDomain().getCodeSource().getLocation().getPath())
                    .getFileName()
                    .toString()
                    .replace(".jar", ""))
            .collect(Collectors.joining(", "))
        + "; hibernate.criteria.copy_tree="
        + factory.getSessionFactoryOptions().isCriteriaCopyTreeEnabled();
  }

  Object seed() throws Exception {
    try (var connection = pool.getConnection();
        var s = connection.createStatement()) {
      s.execute("drop table if exists flight");
      s.execute(
          "create table flight (id bigint not null primary key, flight_no varchar(8) not null,"
              + " carrier varchar(8) not null, origin varchar(3) not null, destination varchar(3)"
              + " not null, depart_date date not null, price decimal(12,2) not null)");
      for (int id = 1; id <= ROWS; ) {
        var sql = new StringBuilder("insert into flight values ");
        for (int i = 0; i < 500; i++, id++)
          sql.append(i == 0 ? "" : ",")
              .append(
                  "(%d,'F%d','%s','%s','%s','%s',%d.50)"
                      .formatted(
                          id,
                          id,
                          CARRIERS[id % 8],
                          FROM[id % 5],
                          TO[id / 5 % 4],
                          DAY.plusDays(id % 397),
                          500 + id * 7919L % 3000));
        s.execute(sql.toString());
      }
      s.execute("create index by_number on flight (flight_no)");
      s.execute("create index by_route on flight (origin, destination, depart_date)");
      s.execute("create index by_carrier on flight (carrier, depart_date, price)");
    }
    return "ok";
  }

  void fixed() {
    for (int q = 0; q < 4; q++) sink += query(q, 4321).hashCode();
  }

  /** The same rows in every variant? */
  int results() {
    int hash = 0;
    for (int id = 1; id <= 200; id++)
      for (int q = 0; q < 4; q++) hash = 31 * hash + query(q, id * 37).toString().hashCode();
    return hash;
  }

  Object query(int q, int id) {
    var date = DAY.plusDays(id % 397);
    return switch (q) {
      case 0 -> queries.findByFlightNo("F" + id);
      case 1 -> queries.findByOriginAndDestinationAndDepartDate(FROM[id % 5], TO[id / 5 % 4], date);
      case 2 ->
          queries.findByCarrierAndDepartDateAndPriceLessThanEqualOrderByPriceAsc(
              CARRIERS[id % 8], date, MAX);
      default -> queries.countByCarrierAndDepartDate(CARRIERS[id % 8], date);
    };
  }

  static final BigDecimal MAX = new BigDecimal("3000.00");

  /** What Hibernate itself reports about its query plan cache. */
  String cache(int n) {
    var statistics = factory.getStatistics();
    fixed();
    statistics.setStatisticsEnabled(true);
    statistics.clear();
    for (int i = 0; i < n; i++) sink += query(0, 4321).hashCode();
    var answer =
        statistics.getQueryPlanCacheHitCount()
            + " hits, "
            + statistics.getQueryPlanCacheMissCount()
            + " misses";
    statistics.setStatisticsEnabled(false);
    return answer;
  }

  /** Average µs per query, the four queries in turn, one thread. */
  double time(int ms) {
    long n = 0, hash = 0, start = System.nanoTime(), end = start + ms * 1_000_000L, now;
    do {
      int id = 1 + ThreadLocalRandom.current().nextInt(ROWS);
      for (int q = 0; q < 4; q++) hash += query(q, id).hashCode();
      n += 4;
      now = System.nanoTime();
    } while (now < end);
    sink += hash;
    return (now - start) / 1e3 / n;
  }

  /**
   * Several threads, because one thread that waits for MySQL makes too few calls for the JIT
   * compiler.
   */
  Object warm(int ms, int threads) throws Exception {
    try (var pool = Executors.newFixedThreadPool(threads)) {
      for (var running : pool.invokeAll(Collections.nCopies(threads, () -> time(ms))))
        running.get();
    }
    return "ok";
  }

  long bytes(int n) {
    var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    long before = threads.getCurrentThreadAllocatedBytes();
    for (int i = 0; i < n; i++) sink += query(i % 4, 1 + i % ROWS).hashCode();
    return (threads.getCurrentThreadAllocatedBytes() - before) / n;
  }
}
