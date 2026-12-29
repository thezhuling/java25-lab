package lab.orm;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import lab.orm.client.ClientApp;
import lab.orm.datajdbc.DataJdbcApp;
import lab.orm.jpa.JpaApp;
import lab.orm.model.Filter;
import lab.orm.model.Offer;
import lab.orm.model.Quote;
import lab.orm.model.Quotes;
import lab.orm.model.Reports;
import lab.orm.model.Rule;
import lab.orm.model.Rules;
import lab.orm.model.Search;
import lab.orm.mybatis.MybatisApp;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.TransactionManager;

/**
 * One version in one JVM. It only sees the four interfaces, so all versions are called in the same
 * way.
 */
class Child {
  static final Map<String, Class<?>> APPS =
      Map.of(
          "jpa",
          JpaApp.class,
          "datajdbc",
          DataJdbcApp.class,
          "client",
          ClientApp.class,
          "mybatis",
          MybatisApp.class);
  static final LocalDate DAY = LocalDate.of(2031, 6, 10);

  final Rules rules;
  final Quotes quotes;
  final Search search;
  final Reports reports;
  final DataSource pool;
  final Random random =
      new Random(); // no fixed seed: four JVMs writing the same prices would spare JPA its updates
  final int seeded;
  final int
      band; // the versions change different quotes, or they would wait for each other during the

  // warm-up

  Child(ConfigurableApplicationContext context, int band) throws Exception {
    this.band = band;
    rules = context.getBean(Rules.class);
    quotes = context.getBean(Quotes.class);
    search = context.getBean(Search.class);
    reports = context.getBean(Reports.class);
    pool = context.getBean(DataSource.class);
    try (var c = pool.getConnection();
        var rs = c.createStatement().executeQuery("select count(*) from quote")) {
      rs.next();
      seeded = rs.getInt(1);
    }
  }

  static void main(String[] args) throws Exception {
    if (args[0].equals("probe")) {
      Probes.serve(args[1]);
      return;
    }
    try (var context =
        SpringApplication.run(APPS.get(args[0]), "--spring.datasource.url=" + args[1])) {
      var child = new Child(context, Main.STACKS.indexOf(args[0]));
      answer(
          "Boot "
              + SpringBootVersion.getVersion()
              + ", MyBatis "
              + org.apache.ibatis.session.SqlSessionFactory.class
                  .getPackage()
                  .getImplementationVersion()
              + ", "
              + context.getBean(TransactionManager.class).getClass().getSimpleName()
              + ", pool "
              + context.getEnvironment().getProperty("spring.datasource.hikari.maximum-pool-size"));
      for (String line; (line = IO.readln()) != null; ) answer(child.serve(line.split(" ")));
    }
  }

  static void answer(Object o) {
    System.out.println("R " + o);
  }

  Object serve(String[] c) throws Exception {
    return switch (c[0]) {
      case "add" -> rules.add(new Rule(null, "alpha", "CX", new BigDecimal("3.50"), true));
      case "get" -> rules.get(Long.parseLong(c[1]));
      case "markup" -> {
        rules.changeMarkup(Long.parseLong(c[1]), new BigDecimal("9.99"));
        yield "ok";
      }
      case "delete" -> {
        rules.delete(Long.parseLong(c[1]));
        yield "ok";
      }
      case "save" -> quotes.save(quote());
      case "quote" -> text(quotes.get(Long.parseLong(c[1])));
      case "price" -> {
        quotes.changePrice(
            Long.parseLong(c[1]), 5 * Long.parseLong(c[1]) - 3, new BigDecimal("777.77"));
        yield "ok";
      }
      case "search" ->
          search.find(
              switch (c[1]) {
                case "0" -> new Filter(null, null, null, List.of());
                case "1" -> new Filter("SQ", null, null, List.of());
                default -> filter("CX");
              });
      case "report" -> reports.topCarriers(DAY, DAY.plusDays(6));
      case "once" -> {
        operation(c[1]).call();
        yield "ok";
      }
      case "time" -> time(operation(c[1]), Integer.parseInt(c[2]));
      default -> throw new IllegalArgumentException(c[0]);
    };
  }

  /** Different ids on every call. */
  Callable<Object> operation(String name) {
    return switch (name) {
      case "ping" ->
          () -> {
            try (var c = pool.getConnection();
                var s = c.prepareStatement("select 1");
                var rs = s.executeQuery()) {
              rs.next();
              return rs.getInt(1);
            }
          };
      case "get" -> () -> rules.get(1 + random.nextInt(1000));
      case "save" -> () -> quotes.save(quote());
      case "quote" -> () -> quotes.get(1 + random.nextInt(seeded * 9 / 10));
      case "price" ->
          () -> {
            long id = seeded * 9 / 10 + 1 + band * (seeded / 40) + random.nextInt(seeded / 40 - 5);
            quotes.changePrice(
                id,
                5 * id - random.nextInt(5),
                BigDecimal.valueOf(50_000 + random.nextInt(300_000), 2));
            return null;
          };
      case "search" ->
          () ->
              search.find(
                  filter(
                      List.of("CX", "SQ", "TG", "KA", "MH", "GA", "VN", "PR")
                          .get(random.nextInt(8))));
      case "report" ->
          () -> {
            var from = DAY.plusDays(random.nextInt(60));
            return reports.topCarriers(from, from.plusDays(6));
          };
      default -> throw new IllegalArgumentException(name);
    };
  }

  static long sink;

  static Object time(Callable<Object> op, int ms) throws Exception {
    var ns = new long[1 << 16];
    int n = 0;
    long end = System.nanoTime() + ms * 1_000_000L;
    for (long t = System.nanoTime(); t < end && n < ns.length; ) {
      var o = op.call();
      if (o != null) sink += o.hashCode();
      long now = System.nanoTime();
      ns[n++] = now - t;
      t = now;
    }
    Arrays.sort(ns, 0, n);
    return ns[n / 2] / 1e3;
  }

  static Filter filter(String carrier) {
    return new Filter(carrier, "ECONOMY", new BigDecimal("2500.00"), List.of("alpha", "gamma"));
  }

  static Quote quote() {
    Set<Offer> offers = new LinkedHashSet<>();
    for (int i = 0; i < 5; i++)
      offers.add(
          new Offer(
              null,
              "alpha",
              "F10" + i,
              "ZZ",
              "ECONOMY",
              BigDecimal.valueOf(100_000 + i, 2),
              LocalDate.of(2032, 7, 1).atTime(8 + i, 0)));
    return new Quote(null, "HKG", "SIN", LocalDate.of(2032, 7, 1), 2, offers);
  }

  /** The offers are a set, sort them so that equal quotes have equal texts. */
  static String text(Quote q) {
    if (q == null) return "null";
    return new Quote(q.id(), q.origin(), q.destination(), q.departDate(), q.adults(), Set.of())
        + " "
        + q.offers().stream().sorted(Comparator.comparing(Offer::id)).toList();
  }
}
