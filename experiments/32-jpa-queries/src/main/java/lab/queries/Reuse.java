package lab.queries;

import static lab.queries.Fetching.inTransaction;
import static lab.queries.data.Watch.show;

import java.math.BigDecimal;
import lab.queries.data.App;
import lab.queries.data.Offer;
import lab.queries.data.Offer_;
import lab.queries.data.Offers;
import lab.queries.data.Quote;
import lab.queries.data.Quote_;
import lab.queries.data.Quotes;
import org.springframework.data.jpa.domain.UpdateSpecification;

class Reuse {
  static void run() {
    try (var context = App.start()) {
      var quotes = context.getBean(Quotes.class);
      var fromHongKong = Conditions.origin("HKG");
      show("P9 select", () -> quotes.findAll(fromHongKong).size() + " quotes");
      show("P9 count", () -> quotes.count(fromHongKong));
      var mark =
          UpdateSpecification.<Quote>update((q, update, _) -> update.set(Quote_.note, "checked"))
              .where(fromHongKong);
      show(
          "P9 update, quote 1 was loaded before in the same transaction",
          () ->
              inTransaction(
                  context,
                  em -> {
                    var quote = quotes.findById(1L).orElseThrow();
                    long changed = quotes.update(mark);
                    var after = quote.getNote();
                    var again = quotes.findAll(fromHongKong).getFirst();
                    var queried = again.getNote();
                    em.refresh(quote);
                    return changed
                        + " updated, the object says "
                        + after
                        + ", queried again "
                        + queried
                        + " (same object: "
                        + (again == quote)
                        + "), after refresh "
                        + quote.getNote();
                  }));
      show(
          "P9 the same with JPQL, then clear() instead of refresh",
          () ->
              inTransaction(
                  context,
                  em -> {
                    var quote = quotes.findById(1L).orElseThrow();
                    quotes.update(
                        UpdateSpecification.<Quote>update(
                                (_, update, _) -> update.set(Quote_.note, "checked twice"))
                            .where(fromHongKong));
                    var queried =
                        em.createQuery("select q from Quote q where q.id = 1", Quote.class)
                            .getSingleResult()
                            .getNote();
                    em.clear();
                    return "the object says "
                        + quote.getNote()
                        + ", queried again "
                        + queried
                        + ", after clear "
                        + quotes.findById(1L).orElseThrow().getNote();
                  }));

      // offers, because the foreign keys do not let us delete quotes
      var offers = context.getBean(Offers.class);
      var cheap = Conditions.cheaperThan(new BigDecimal(200));
      System.out.println("\nP9 one condition, four uses, expected: 3 offers each time");
      show("P9 findAll(cheap)", () -> offers.findAll(cheap).size());
      show("P9 count(cheap)", () -> offers.count(cheap));
      show(
          "P9 update(... where(cheap))",
          () ->
              offers.update(
                  UpdateSpecification.<Offer>update(
                          (_, update, _) -> update.set(Offer_.flightNo, "XX1"))
                      .where(cheap)));
      show("P9 delete(cheap)", () -> offers.delete(cheap));
      show(
          "P9 delete, but the condition was not given, 27 offers are left",
          () -> offers.delete(Conditions.cheaperThan(null)) + " deleted");
    }
  }
}
