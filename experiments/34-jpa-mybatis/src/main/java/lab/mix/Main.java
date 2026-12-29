package lab.mix;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import lab.mix.data.DynamicFare;
import lab.mix.data.Fare;
import lab.mix.data.Fares;
import lab.mix.data.Promo;
import lab.mix.data.Promos;
import lab.mix.data.VersionedFare;
import lab.mix.mapper.CachedFareMapper;
import lab.mix.mapper.FareMapper;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.jdbc.DataSourceUnwrapper;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/** JPA and MyBatis in one transaction: who sees what, and which SQL is sent. Nothing is timed. */
public class Main {
  static final int REQUIRED = TransactionDefinition.PROPAGATION_REQUIRED,
      SUPPORTS = TransactionDefinition.PROPAGATION_SUPPORTS,
      DEFAULT = TransactionDefinition.ISOLATION_DEFAULT,
      READ_COMMITTED = TransactionDefinition.ISOLATION_READ_COMMITTED;

  final ConfigurableApplicationContext context;
  final Steps s;
  final EntityManager em;
  final Fares fares;
  final Promos promos;
  final FareMapper mapper;
  final CachedFareMapper cached;
  final SqlSession session;

  /** Injects the EntityManager that follows the transaction. */
  static class Shared {
    @PersistenceContext EntityManager em;
  }

  Main(ConfigurableApplicationContext context, Database db) {
    this.context = context;
    s =
        new Steps(
            db,
            context.getBean(PlatformTransactionManager.class),
            context.getBean(JdbcClient.class));
    var shared = new Shared();
    context.getAutowireCapableBeanFactory().autowireBean(shared);
    em = shared.em;
    fares = context.getBean(Fares.class);
    promos = context.getBean(Promos.class);
    mapper = context.getBean(FareMapper.class);
    cached = context.getBean(CachedFareMapper.class);
    session = context.getBean(SqlSession.class);
  }

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    try (var db = new Database()) {
      if (check != null) {
        ExerciseCheck.run(Path.of(check), db);
        return;
      }
      start(
          db,
          main -> {
            System.out.println(
                "Boot "
                    + SpringBootVersion.getVersion()
                    + ", Hibernate "
                    + org.hibernate.Version.getVersionString()
                    + ", MyBatis "
                    + SqlSession.class.getPackage().getImplementationVersion()
                    + ", mybatis-spring "
                    + org.mybatis.spring.SqlSessionTemplate.class
                        .getPackage()
                        .getImplementationVersion()
                    + ", MySQL "
                    + db.rows("select version()").getFirst()
                    + "\nRow 1 always starts as: price 100.00, note old, version 0");
            System.out.println("\n=== FIRST: one transaction, one connection");
            main.connections();
            System.out.println("\n=== EXPERIMENT 1: JPA has changed it, MyBatis does not see it");
            main.notFlushed();
            main.fixesOfFlush();
            System.out.println("\n=== EXPERIMENT 2: somebody still holds the old value");
            main.localCache();
            main.matrix("scope SESSION", "nothing", "flushCache=TRUE", "clearCache()");
            main.sharedObject();
            main.snapshot();
            main.reverse();
            main.versioned();
            System.out.println("\n=== OPTIONAL");
            main.secondLevel();
            new Migration(main).run();
          });
      System.out.println("\n=== AGAIN with connection-fetch=lazy");
      start(db, Main::connections, "--spring.datasource.connection-fetch=lazy");
      System.out.println("\n=== AGAIN with mybatis.configuration.local-cache-scope=statement");
      start(
          db,
          main -> {
            main.matrix("scope STATEMENT", "nothing");
            main.sharedObject();
            main.secondLevel();
          },
          "--mybatis.configuration.local-cache-scope=statement");
      System.out.println("\n=== OPTIONAL: other jars, each in its own JVM");
      Variants.run(db);
    }
    System.out.println(
        Steps.wrong == 0
            ? "\nALL COUNTS CONFIRMED BY MYSQL"
            : "\nPROBLEMS: " + Steps.wrong + " counts differ from MySQL");
    if (Steps.wrong > 0) System.exit(1);
  }

  static void start(Database db, Consumer<Main> body, String... options) throws Exception {
    var all = new ArrayList<>(List.of(options));
    all.add("--spring.datasource.url=" + Database.URL);
    try (var context = SpringApplication.run(App.class, all.toArray(String[]::new))) {
      db.awaitPool(3);
      body.accept(new Main(context, db));
    }
  }

  static BigDecimal money(String s) {
    return new BigDecimal(s);
  }

  Fare find() {
    return s.get(
        "fare = fares.findById(1)", () -> fares.findById(1L).orElseThrow(), Fare::getPrice);
  }

  void setPrice(Fare fare, String price) {
    s.run("fare.setPrice(" + price + ")", () -> fare.setPrice(money(price)));
  }

  void read() {
    s.get("mapper.price(1)", () -> mapper.price(1));
  }

  void write() {
    s.get("mapper.setPrice(1, 120)", () -> mapper.setPrice(1, money("120")));
  }

  static void fail() {
    throw new IllegalStateException("business error");
  }

  int active() {
    var root = DataSourceUnwrapper.unwrapRoot(context.getBean(DataSource.class));
    return ((HikariDataSource) root).getHikariPoolMXBean().getActiveConnections();
  }

  long jpaConnection() {
    return ((Number) em.createNativeQuery("select connection_id()").getSingleResult()).longValue();
  }

  /** While MyBatis is still handing out rows, JPA asks for a connection. */
  void nested() {
    s.run(
        "mapper.eachConnection(id -> em asks for connection_id())",
        () ->
            mapper.eachConnection(row -> {
              int before = active();
              long jpa = jpaConnection();
              s.note(
                  "  inside: %s, in use before JPA asks: %d, after its answer: %d"
                      .formatted(
                          jpa == row.getResultObject()
                              ? "the same connection"
                              : "another connection",
                          before,
                          active()));
            }));
  }

  void connections() {
    s.scenario(
        "P1",
        "with a transaction",
        () -> {
          s.note(
              "transaction managers: "
                  + context.getBeansOfType(PlatformTransactionManager.class).values().stream()
                      .map(m -> m.getClass().getSimpleName())
                      .toList());
          s.tx(this::nested);
        });
    s.scenario("P1", "without a transaction", this::nested);
    s.scenario(
        "P1",
        "with a transaction, then an exception",
        () ->
            s.tx(() -> {
              write();
              var row2 = fares.findById(2L).orElseThrow();
              row2.setPrice(money("222"));
              s.run("change row 2 with JPA, em.flush()", em::flush);
              s.run("throw", Main::fail);
            }));
    s.note("committed row 2: " + s.db.committed(2));
    s.scenario(
        "P1",
        "without a transaction, then an exception",
        () -> {
          write();
          s.run("throw", Main::fail);
        });
  }

  void notFlushed() {
    s.scenario(
        "P2",
        "a managed object is changed",
        () ->
            s.tx(() -> {
              setPrice(find(), "120");
              read();
              s.witness();
            }));
    s.scenario(
        "P2",
        "does save() help?",
        () ->
            s.tx(() -> {
              var fare = find();
              setPrice(fare, "120");
              s.run("fares.save(fare)", () -> fares.save(fare));
              read();
            }));
    s.scenario(
        "P2",
        "the same place, but JPA asks",
        () ->
            s.tx(() -> {
              setPrice(find(), "120");
              s.get("fares.price(1), JPQL", () -> fares.price(1));
              read();
            }));
    s.scenario(
        "P2",
        "a new object, the database makes the key",
        () ->
            s.tx(() -> {
              var fare = new Fare();
              fare.setRoute("HKG-MNL");
              fare.setPrice(money("50"));
              s.run("em.persist(fare), price 50", () -> em.persist(fare));
              setPrice(fare, "60");
              s.get("mapper.price(4)", () -> mapper.price(4));
            }));
    s.scenario(
        "P2",
        "a new object, the program sets the key",
        () ->
            s.tx(() -> {
              s.run("em.persist(new Promo(SALE))", () -> em.persist(new Promo("SALE", 5)));
              s.get("mapper.promos(SALE)", () -> mapper.promos("SALE"));
            }));
    s.scenario(
        "P2",
        "the same with save() of Spring Data",
        () ->
            s.tx(() -> {
              s.run("promos.save(new Promo(SALE))", () -> promos.save(new Promo("SALE", 5)));
              s.get("mapper.promos(SALE)", () -> mapper.promos("SALE"));
            }));
  }

  void fixesOfFlush() {
    for (var fix : List.of("em.flush()", "fares.saveAndFlush(fare)"))
      s.scenario(
          "P3",
          fix + ", another object is dirty too, and fare changes once more",
          () ->
              s.tx(() -> {
                var fare = find();
                s.run(
                    "row 2 .setNote(sale)", () -> fares.findById(2L).orElseThrow().setNote("sale"));
                setPrice(fare, "120");
                s.run(
                    fix,
                    () -> {
                      if (fix.startsWith("em")) em.flush();
                      else fares.saveAndFlush(fare);
                    });
                read();
                setPrice(fare, "130");
              }));
    s.scenario(
        "P3",
        "flush, then an exception",
        () ->
            s.tx(() -> {
              setPrice(find(), "120");
              s.run("em.flush()", em::flush);
              read();
              s.run("throw", Main::fail);
            }));
    s.scenario(
        "P3",
        "other order: MyBatis first",
        () ->
            s.tx(() -> {
              read();
              setPrice(find(), "120");
            }));
    s.scenario(
        "P3",
        "two transactions one after the other, the second fails",
        () -> {
          s.tx(() -> setPrice(find(), "120"));
          s.tx(() -> {
            read();
            s.run("throw", Main::fail);
          });
        });
    s.scenario(
        "P3",
        "an inner transaction, the outer one has already read",
        () ->
            s.tx(() -> {
              s.get("mapper.samePrice(1)", () -> mapper.samePrice(1));
              s.other("REQUIRES_NEW { price = 120 }", this::change);
              s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
              s.witness();
            }));
    s.scenario(
        "P3",
        "an inner transaction, the outer one has not read yet",
        () ->
            s.tx(() -> {
              s.other("REQUIRES_NEW { price = 120 }", this::change);
              read();
            }));
  }

  void change() {
    fares.findById(1L).orElseThrow().setPrice(money("120"));
  }

  void changeAndFlush() {
    s.run(
        "JPA: price = 120, em.flush()",
        () -> {
          change();
          em.flush();
        });
  }

  void localCache() {
    s.scenario(
        "P4",
        "the same mapper method twice, JPA has flushed in between",
        () ->
            s.tx(() -> {
              read();
              changeAndFlush();
              read();
              s.witness();
              s.get("mapper.samePrice(1)", () -> mapper.samePrice(1));
            }));
    s.scenario(
        "P4",
        "MyBatis updates another table in between",
        () ->
            s.tx(() -> {
              read();
              changeAndFlush();
              s.get("mapper.touchPromos()", mapper::touchPromos);
              read();
            }));
    s.scenario(
        "P4",
        "no transaction around it",
        () -> {
          read();
          s.other("JPA: its own transaction, price = 120", this::change);
          read();
        });
    s.scenario(
        "P4",
        "a method with propagation SUPPORTS, so there is no real transaction",
        () ->
            s.tx(
                SUPPORTS,
                DEFAULT,
                () -> {
                  read();
                  s.other("JPA: its own transaction, price = 120", this::change);
                  read();
                  s.witness();
                }));
  }

  /** Two causes, two fixes: the result of the second read. */
  void matrix(String scope, String... fixes) {
    for (boolean flush : new boolean[] {false, true})
      for (var fix : fixes)
        s.scenario(
            "P5",
            scope + ", " + (flush ? "flush" : "NO flush") + ", " + fix,
            () ->
                s.tx(() -> {
                  boolean fresh = fix.startsWith("flushCache");
                  s.quiet(() -> fresh ? mapper.freshPrice(1) : mapper.price(1));
                  s.run(
                      "after a first read: JPA price = 120" + (flush ? ", flush" : ""),
                      () -> {
                        change();
                        if (flush) em.flush();
                        if (fix.startsWith("clear")) session.clearCache();
                      });
                  s.get("second read", () -> fresh ? mapper.freshPrice(1) : mapper.price(1));
                }));
  }

  void sharedObject() {
    s.scenario(
        "P5",
        "the result of a query is changed by the caller",
        () ->
            s.tx(() -> {
              var first = mapper.bean(1);
              s.run("bean = mapper.bean(1); bean.setNote(MINE)", () -> first.setNote("MINE"));
              s.get("mapper.bean(1)", () -> mapper.bean(1));
              s.get("   the same object?", () -> mapper.bean(1) == first);
              s.run("mapper.lines().removeFirst()", () -> mapper.lines().removeFirst());
              s.get("mapper.lines().size()", () -> mapper.lines().size());
            }));
  }

  void snapshot() {
    for (int isolation : new int[] {DEFAULT, READ_COMMITTED})
      s.scenario(
          "P6",
          (isolation == DEFAULT ? "REPEATABLE READ" : "READ COMMITTED")
              + ", flushCache=TRUE, somebody else commits",
          () ->
              s.tx(
                  REQUIRED,
                  isolation,
                  () -> {
                    s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
                    s.other("REQUIRES_NEW { price = 120 }", this::change);
                    s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
                    s.witness();
                    s.get("mapper.lockedPrice(1), for update", () -> mapper.lockedPrice(1));
                    s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
                  }));
    s.scenario(
        "P6",
        "REPEATABLE READ, the change is our own",
        () ->
            s.tx(() -> {
              s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
              changeAndFlush();
              s.get("mapper.freshPrice(1)", () -> mapper.freshPrice(1));
            }));
  }

  void reverse() {
    s.scenario(
        "P7",
        "MyBatis changes the row, JPA reads it again, nothing is dirty",
        () ->
            s.tx(() -> {
              find();
              write();
              find();
              s.get("fares.load(1), JPQL for the object", () -> fares.load(1), Fare::getPrice);
              s.get("fares.price(1), JPQL for one column", () -> fares.price(1));
            }));
    s.scenario(
        "P7",
        "MyBatis changes the price, JPA only the note",
        () ->
            s.tx(() -> {
              var fare = find();
              write();
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
            }));
    s.scenario(
        "P7",
        "refresh first, then change the note",
        () ->
            s.tx(() -> {
              var fare = find();
              write();
              s.run("em.refresh(fare)", () -> em.refresh(fare));
              s.note("fare.getPrice() = " + fare.getPrice());
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
            }));
    s.scenario(
        "P7",
        "change the note first, then refresh",
        () ->
            s.tx(() -> {
              var fare = find();
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
              write();
              s.run("em.refresh(fare)", () -> em.refresh(fare));
              s.note("fare.getNote() = " + fare.getNote());
            }));
    s.scenario(
        "P7",
        "flush before MyBatis writes, refresh after it",
        () ->
            s.tx(() -> {
              var fare = find();
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
              s.run("em.flush()", em::flush);
              write();
              s.run("em.refresh(fare)", () -> em.refresh(fare));
            }));
    s.scenario(
        "P7",
        "clear, then change the old object",
        () ->
            s.tx(() -> {
              var fare = find();
              write();
              s.run("em.clear()", em::clear);
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
              find();
            }));
    s.scenario(
        "P7",
        "@DynamicUpdate",
        () ->
            s.tx(() -> {
              var fare =
                  s.get(
                      "fare = em.find(DynamicFare, 1)",
                      () -> em.find(DynamicFare.class, 1L),
                      DynamicFare::getPrice);
              write();
              s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
              s.run("em.flush()", em::flush);
              s.note("fare.getPrice() = " + fare.getPrice());
            }));
  }

  void versioned() {
    for (boolean two : new boolean[] {false, true})
      for (boolean bump : new boolean[] {false, true})
        s.scenario(
            "P8",
            "@Version, MyBatis in "
                + (two ? "ANOTHER transaction" : "the same transaction")
                + (bump
                    ? ", its UPDATE adds 1 to the version"
                    : ", its UPDATE ignores the version"),
            () ->
                s.tx(() -> {
                  var fare =
                      s.get(
                          "fare = em.find(VersionedFare, 1)",
                          () -> em.find(VersionedFare.class, 1L),
                          f -> f.getPrice() + " v" + f.getVersion());
                  Runnable update =
                      () -> {
                        if (bump) mapper.setPriceAndVersion(1, money("120"));
                        else mapper.setPrice(1, money("120"));
                      };
                  if (two) s.other("REQUIRES_NEW { MyBatis price = 120 }", update);
                  else s.run("MyBatis price = 120", update);
                  s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
                }));
  }

  void secondLevel() {
    context.getBean(SqlSessionFactory.class).getConfiguration().getCaches().forEach(c -> c.clear());
    s.scenario(
        "P9",
        "second level cache, three transactions",
        () -> {
          s.tx(() -> s.get("cached.line(1)", () -> cached.line(1)));
          s.tx(this::changeAndFlush);
          s.tx(() -> s.get("cached.line(1)", () -> cached.line(1)));
          s.tx(() -> s.get("cached.touchRow2(x)", () -> cached.touchRow2("x")));
          s.tx(() -> s.get("cached.line(1)", () -> cached.line(1)));
        });
  }
}
