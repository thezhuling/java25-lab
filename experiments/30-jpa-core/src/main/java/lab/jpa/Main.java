package lab.jpa;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * Which SQL does JPA send, and when? Every step of the code is printed with the SQL it has sent,
 * "-" means none. LAB_SQL=1 also turns on the SQL log of Hibernate, the way you would do it in an
 * application.
 */
public class Main {
  static final boolean LOG = "1".equals(System.getenv("LAB_SQL"));

  final Steps s;
  final EntityManager em;
  final Fares fares;
  final VersionedFares versioned;

  Main(Steps s, ConfigurableApplicationContext context) {
    this.s = s;
    em = context.getBean(EntityManager.class);
    fares = context.getBean(Fares.class);
    versioned = context.getBean(VersionedFares.class);
  }

  public static void main(String[] args) throws Exception {
    var check = System.getenv("LAB_CHECK");
    try (var db = new Database()) {
      if (check != null) {
        ExerciseCheck.run(Path.of(check), db);
        return;
      }
      var options = new ArrayList<>(List.of("--spring.datasource.url=" + Database.URL));
      if (LOG)
        options.addAll(
            List.of(
                "--logging.level.org.hibernate.SQL=debug",
                "--logging.level.org.hibernate.orm.jdbc.bind=trace",
                "--logging.pattern.console=      log %logger{0} %msg%n"));
      try (var context = SpringApplication.run(App.class, options.toArray(String[]::new))) {
        db.awaitPool(3);
        System.out.println(
            "Boot "
                + SpringBootVersion.getVersion()
                + ", Spring Data JPA "
                + org.springframework.data.jpa.repository.JpaRepository.class
                    .getPackage()
                    .getImplementationVersion()
                + ", Hibernate "
                + org.hibernate.Version.getVersionString()
                + "; row 1 is always: price 100.00, note old");
        var steps = new Steps(db, context.getBean(PlatformTransactionManager.class));
        var main = new Main(steps, context);
        System.out.println("\n=== EXPERIMENT 1: states, dirty checking, flush, lazy loading");
        main.states();
        main.managed();
        main.detached();
        main.created();
        main.flush();
        main.readOnly();
        main.lazy();
        main.merge();
        System.out.println("\n=== EXPERIMENT 2: two transactions change the same row");
        main.twoTransactions();
        System.out.println(
            "\n"
                + "=== HOW MANY SQL? The number after each snippet was derived from the rules"
                + " before running it");
        main.quiz();
        System.out.println("\n=== OPTIONAL: cascade and orphanRemoval");
        main.optional();
        System.out.println(
            steps.wrong == 0
                ? "\nALL COUNTS CONFIRMED BY THE SERVER"
                : "\nPROBLEMS: " + steps.wrong);
        if (steps.wrong > 0) System.exit(1);
      }
    }
  }

  static BigDecimal money(String s) {
    return new BigDecimal(s);
  }

  Fare find(long id) {
    return s.get("fare = findById(" + id + ")", () -> fares.findById(id).orElseThrow());
  }

  /** Loaded in a transaction that is over, so it is detached. Not part of the count. */
  Fare detachedFare() {
    return s.prepare(() -> fares.findById(1L).orElseThrow());
  }

  static Fare fresh() {
    var f = new Fare();
    f.setRoute("HKG-MNL");
    f.setPrice(money("50"));
    return f;
  }

  void states() {
    s.scenario(
        "S1",
        "new, managed, detached, managed again, removed",
        -1,
        () ->
            s.tx(() -> {
              var fare = fresh();
              s.note("new:      contains = " + em.contains(fare) + ", id = " + fare.getId());
              s.run("em.persist(fare)", () -> em.persist(fare));
              s.note("managed:  contains = " + em.contains(fare) + ", id = " + fare.getId());
              s.run("em.detach(fare)", () -> em.detach(fare));
              s.note("detached: contains = " + em.contains(fare) + ", id = " + fare.getId());
              var copy = s.get("copy = em.merge(fare)", () -> em.merge(fare));
              s.note(
                  "merge:    contains(copy) = "
                      + em.contains(copy)
                      + ", contains(fare) = "
                      + em.contains(fare));
              s.run("em.remove(copy)", () -> em.remove(copy));
              s.note("removed:  contains(copy) = " + em.contains(copy));
            }));
    s.scenario(
        "S2",
        "removed, then persisted again",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("em.remove(fare)", () -> em.remove(fare));
              s.run("em.persist(fare)", () -> em.persist(fare));
              s.note("managed:  contains = " + em.contains(fare));
            }));
  }

  void managed() {
    s.scenario(
        "P1",
        "managed, no save()",
        -1,
        () -> {
          s.tx(() -> {
            var fare = find(1);
            s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
            Trace.stackOfNextUpdate = new ArrayList<>();
          });
          System.out.println("P1   who sends the UPDATE, innermost first:");
          Trace.stackOfNextUpdate.stream()
              .filter(f ->
                  f.matches(
                      "(EntityUpdateAction|ActionQueue|AbstractFlushingEventListener|DefaultFlushEventListener|SessionImpl|TransactionImpl|JpaTransactionManager)\\..*"))
              .forEach(f -> System.out.println("P1      " + f));
          Trace.stackOfNextUpdate = null;
        });
    s.scenario(
        "P1",
        "managed, with save()",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              var saved = s.get("saved = save(fare)", () -> fares.save(fare));
              s.note("saved == fare: " + (saved == fare));
            }));
    s.scenario(
        "P1",
        "changed and changed back",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run("fare.setPrice(100.00)", () -> fare.setPrice(money("100.00")));
            }));
    s.scenario(
        "P1",
        "100.00 becomes 100.0",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(100.0)", () -> fare.setPrice(money("100.0")));
            }));
  }

  void detached() {
    s.scenario(
        "P2",
        "detached, no save()",
        -1,
        () -> {
          var fare = detachedFare();
          s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
        });
    s.scenario(
        "P2",
        "detached, save() in a transaction",
        -1,
        () -> {
          var fare = detachedFare();
          fare.setPrice(money("120"));
          s.tx(() -> {
            var saved = s.get("saved = save(fare)", () -> fares.save(fare));
            s.note("saved == fare: " + (saved == fare));
          });
        });
    s.scenario(
        "P2",
        "detached, nothing changed",
        -1,
        () -> {
          var fare = detachedFare();
          s.tx(() -> s.run("save(fare)", () -> fares.save(fare)));
        });
    s.scenario(
        "P2",
        "no transaction around it",
        -1,
        () -> {
          var fare = find(1);
          s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
          s.run("save(fare)", () -> fares.save(fare));
        });
  }

  void created() {
    s.scenario(
        "P3",
        "a new row",
        -1,
        () ->
            s.tx(() -> {
              var fare = fresh();
              s.run("save(fare)", () -> fares.save(fare));
              s.note("id = " + fare.getId());
              s.run("fare.setNote(x)", () -> fare.setNote("x"));
            }));
  }

  void flush() {
    flushed("JPQL on the same table", "countFares()", () -> fares.countFares());
    flushed("JPQL on another table", "countOffers()", () -> fares.countOffers());
    flushed("another row by id", "findById(2)", () -> fares.findById(2L));
    flushed("native SQL on another table", "countOffersNative()", () -> fares.countOffersNative());
    flushed("by hand", "flush()", () -> fares.flush());
    s.scenario(
        "P4",
        "flush, then roll back",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run("flush()", () -> fares.flush());
              s.run(
                  "throw",
                  () -> {
                    throw new IllegalStateException("something went wrong");
                  });
            }));
  }

  void flushed(String title, String code, Runnable next) {
    s.scenario(
        "P4",
        title,
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run(code, next);
            }));
  }

  void readOnly() {
    s.scenario(
        "P5",
        "read-only transaction",
        -1,
        () ->
            s.readOnly(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run("flush()", () -> em.flush());
            }));
    s.scenario(
        "P5",
        "read-only transaction, new row",
        -1,
        () -> s.readOnly(() -> s.run("save(new fare)", () -> fares.save(fresh()))));
    s.scenario(
        "P5",
        "read-only inside a writing transaction",
        -1,
        () ->
            s.tx(() ->
                s.tx(
                    "inner ",
                    TransactionDefinition.PROPAGATION_REQUIRED,
                    true,
                    () -> {
                      var fare = find(1);
                      s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
                    })));
  }

  void lazy() {
    s.scenario(
        "P6",
        "inside the transaction",
        -1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              var offers = s.get("offers = fare.getOffers()", fare::getOffers);
              s.run("offers.size()", offers::size);
              s.run("offers.size()", offers::size);
            }));
    s.scenario(
        "P6",
        "after the transaction",
        -1,
        () -> {
          var fare = detachedFare();
          var offers = s.get("offers = fare.getOffers()", fare::getOffers);
          s.run("offers.size()", offers::size);
        });
    s.scenario(
        "P6",
        "many-to-one, after the transaction",
        -1,
        () -> {
          var offer = new Offer[1];
          s.tx(() -> offer[0] = s.get("offer = find(Offer, 1)", () -> em.find(Offer.class, 1L)));
          s.note(
              "offer.getFare() is a "
                  + offer[0].getFare().getClass().getSimpleName().replaceAll("\\$.*", "\\$..."));
          s.run("offer.getFare().getId()", () -> offer[0].getFare().getId());
          s.run("offer.getFare().getPrice()", () -> offer[0].getFare().getPrice());
        });
  }

  void merge() {
    s.scenario(
        "P7",
        "only id, route and price are filled in",
        -1,
        () ->
            s.tx(() -> {
              var form = fresh();
              form.setId(1L);
              s.run("save(form)", () -> fares.save(form));
            }));
    s.scenario(
        "P7",
        "an id that does not exist",
        -1,
        () ->
            s.tx(() -> {
              var form = fresh();
              form.setId(999L);
              s.run("save(form)", () -> fares.save(form));
            }));
  }

  void twoTransactions() {
    s.scenario(
        "P8",
        "without @Version: B changes the price, A changes the note",
        -1,
        () ->
            s.tx(
                "A ",
                TransactionDefinition.PROPAGATION_REQUIRED,
                false,
                () -> {
                  var a = s.get("A findById(1)", () -> fares.findById(1L).orElseThrow());
                  s.tx(
                      "B ",
                      TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                      false,
                      () -> {
                        var b = s.get("B findById(1)", () -> fares.findById(1L).orElseThrow());
                        s.run("B setPrice(120)", () -> b.setPrice(money("120")));
                      });
                  s.run("A setNote(sale)", () -> a.setNote("sale"));
                }));
    s.scenario(
        "P9",
        "with @Version: the same",
        -1,
        () ->
            s.tx(
                "A ",
                TransactionDefinition.PROPAGATION_REQUIRED,
                false,
                () -> {
                  var a = s.get("A findById(1)", () -> versioned.findById(1L).orElseThrow());
                  s.tx(
                      "B ",
                      TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                      false,
                      () -> {
                        var b = s.get("B findById(1)", () -> versioned.findById(1L).orElseThrow());
                        s.run("B setPrice(120)", () -> b.setPrice(money("120")));
                      });
                  s.run("A setNote(sale)", () -> a.setNote("sale"));
                }));
    s.scenario(
        "P9",
        "id given, version null",
        -1,
        () ->
            s.tx(() -> {
              var form = new VersionedFare();
              form.setId(1L);
              form.setRoute("HKG-SIN");
              form.setPrice(money("120"));
              s.run("save(form)", () -> versioned.save(form));
            }));
    // Not predicted: a page has shown version 0, meanwhile the row went to version 1. Where does
    // the old version have to go?
    s.scenario(
        "P9+",
        "old version set on the managed object",
        -1,
        () -> {
          var old = stale();
          s.tx(() -> {
            var fare = s.get("fare = findById(1)", () -> versioned.findById(1L).orElseThrow());
            s.run("fare.setVersion(0)", () -> fare.setVersion(old.getVersion()));
            s.run("fare.setNote(sale)", () -> fare.setNote("sale"));
          });
        });
    s.scenario(
        "P9+",
        "old version in a detached object",
        -1,
        () -> {
          var old = stale();
          old.setNote("sale");
          s.tx(() -> s.run("save(old)", () -> versioned.save(old)));
        });
  }

  /** Version 0 as the page has seen it; somebody else has set the price to 120 since. */
  VersionedFare stale() {
    return s.prepare(() -> {
      var old = versioned.findById(1L).orElseThrow();
      var other = versioned.findById(1L).orElseThrow();
      other.setPrice(money("120"));
      versioned.save(other);
      return old;
    });
  }

  void quiz() {
    s.scenario(
        "Q1",
        "flush in the middle",
        3,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run("flush()", () -> fares.flush());
              s.run("fare.setPrice(130)", () -> fare.setPrice(money("130")));
              s.run("fare.setNote(x)", () -> fare.setNote("x"));
            }));
    s.scenario(
        "Q2",
        "a new row and a query",
        4,
        () ->
            s.tx(() -> {
              var fare = fresh();
              s.run("save(fare)", () -> fares.save(fare));
              s.run("fare.setPrice(60)", () -> fare.setPrice(money("60")));
              s.run("countFares()", () -> fares.countFares());
              s.run("fare.setNote(x)", () -> fare.setNote("x"));
            }));
    s.scenario(
        "Q3",
        "no transaction",
        3,
        () -> {
          var fare = find(1);
          s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
          s.run("save(fare)", () -> fares.save(fare));
          s.run("fare.setNote(late)", () -> fare.setNote("late"));
        });
    s.scenario(
        "Q4",
        "three rows, one of them gets the price it has",
        3,
        () ->
            s.tx(() -> {
              var all = s.get("all = findAll()", fares::findAll);
              s.run("all.get(0).setPrice(1)", () -> all.get(0).setPrice(money("1")));
              s.run("all.get(1).setPrice(200)", () -> all.get(1).setPrice(money("200")));
              s.run("all.get(2).setPrice(3)", () -> all.get(2).setPrice(money("3")));
            }));
    s.scenario(
        "Q5",
        "found twice, then clear()",
        1,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              var again = find(1);
              s.note("the same object: " + (fare == again) + ", price " + again.getPrice());
              s.run("em.clear()", () -> em.clear());
            }));
    s.scenario(
        "Q6",
        "lazy loading, then an exception",
        2,
        () ->
            s.tx(() -> {
              var fare = find(1);
              s.run("fare.setPrice(120)", () -> fare.setPrice(money("120")));
              s.run("fare.getOffers().size()", () -> fare.getOffers().size());
              s.run(
                  "throw",
                  () -> {
                    throw new IllegalStateException("something went wrong");
                  });
            }));
    s.scenario(
        "Q7",
        "both objects changed after save()",
        2,
        () -> {
          var fare = detachedFare();
          fare.setPrice(money("120"));
          s.tx(() -> {
            var saved = s.get("saved = save(fare)", () -> fares.save(fare));
            s.run("fare.setNote(a)", () -> fare.setNote("a"));
            s.run("saved.setNote(b)", () -> saved.setNote("b"));
          });
        });
    s.scenario(
        "Q8",
        "delete, then a query",
        3,
        () ->
            s.tx(() -> {
              s.run("deleteById(1)", () -> fares.deleteById(1L));
              s.run("findAll()", fares::findAll);
            }));
  }

  void optional() {
    s.scenario(
        "O1",
        "cascade = ALL: one persist for the parent",
        -1,
        () ->
            s.tx(() -> {
              var trip = new Trips.Trip();
              for (int i = 0; i < 2; i++) {
                var leg = new Trips.Leg();
                leg.trip = trip;
                trip.legs.add(leg);
              }
              s.run("em.persist(trip with 2 legs)", () -> em.persist(trip));
            }));
    s.scenario(
        "O2",
        "cascade = ALL, no orphanRemoval: a leg taken off the list",
        -1,
        () ->
            s.tx(() -> {
              var trip = s.get("trip = find(1)", () -> em.find(Trips.Trip.class, 1L));
              s.run("trip.legs.remove(0)", () -> trip.legs.removeFirst());
            }));
    s.scenario(
        "O3",
        "cascade = ALL, orphanRemoval = true: the same",
        -1,
        () ->
            s.tx(() -> {
              var trip = s.get("trip = find(1)", () -> em.find(Trips.OrphanTrip.class, 1L));
              s.run("trip.legs.remove(0)", () -> trip.legs.removeFirst());
            }));
    s.scenario(
        "O4",
        "cascade = ALL: remove the parent",
        -1,
        () ->
            s.tx(() -> {
              var trip = s.get("trip = find(1)", () -> em.find(Trips.Trip.class, 1L));
              s.run("em.remove(trip)", () -> em.remove(trip));
            }));
  }
}
