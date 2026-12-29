package lab.queries;

import static lab.queries.data.Watch.show;

import jakarta.persistence.criteria.Predicate;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lab.queries.data.App;
import lab.queries.data.Offer;
import lab.queries.data.Offers;
import lab.queries.data.Quote;
import lab.queries.data.Quote_;
import lab.queries.data.Quotes;
import org.springframework.data.core.TypedPropertyPath;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.criteria.Expressions;
import org.springframework.data.jpa.domain.JpaSort;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.data.jpa.domain.Specification;

class Conditions {
  /** Every condition is optional, null means that the caller did not give it. */
  record Filter(String origin, List<String> destinations, LocalDate from) {}

  /** The old way: strings, and a query object that none of the conditions needs. */
  static Specification<Quote> old(Filter f) {
    return (root, query, cb) -> {
      var all = new ArrayList<Predicate>();
      if (f.origin != null) all.add(cb.equal(root.get("origin"), f.origin));
      if (f.destinations != null) all.add(root.get("destination").in(f.destinations));
      if (f.from != null) all.add(cb.greaterThanOrEqualTo(root.get("departDate"), f.from));
      return cb.and(all.toArray(Predicate[]::new));
    };
  }

  /** The new way: small conditions that can be combined, null inside means "no condition". */
  static PredicateSpecification<Quote> now(Filter f) {
    return PredicateSpecification.allOf(
        origin(f.origin), destinations(f.destinations), from(f.from));
  }

  static PredicateSpecification<Quote> origin(String value) {
    return (q, cb) -> value == null ? null : cb.equal(Expressions.get(q, Quote::getOrigin), value);
  }

  static PredicateSpecification<Quote> destinations(List<String> values) {
    return (q, _) -> values == null ? null : Expressions.get(q, Quote::getDestination).in(values);
  }

  /** With the metamodel instead of a method reference. */
  static PredicateSpecification<Quote> from(LocalDate value) {
    return (q, cb) ->
        value == null ? null : cb.greaterThanOrEqualTo(q.get(Quote_.departDate), value);
  }

  static PredicateSpecification<Offer> cheaperThan(BigDecimal max) {
    return (o, cb) -> max == null ? null : cb.lessThan(Expressions.get(o, Offer::getPrice), max);
  }

  /**
   * The condition on offers is used again inside a subquery. This needs the query object, so it is
   * a Specification.
   */
  static Specification<Quote> hasOffer(PredicateSpecification<Offer> condition) {
    return (q, query, cb) -> {
      var sub = query.subquery(Integer.class);
      var offer = sub.from(Offer.class);
      var belongs = cb.equal(Expressions.get(offer, Offer::getQuote), q);
      var wanted = condition.toPredicate(offer, cb);
      return cb.exists(
          sub.select(cb.literal(1)).where(wanted == null ? belongs : cb.and(belongs, wanted)));
    };
  }

  /** What the front end may sort by. The names are ours, the paths are checked by the compiler. */
  static final Map<String, TypedPropertyPath<Quote, ?>> SORTABLE =
      Map.of(
          "date",
          TypedPropertyPath.of(Quote::getDepartDate),
          "from",
          TypedPropertyPath.of(Quote::getOrigin));

  static Sort sort(String input) {
    var path = SORTABLE.get(input);
    if (path == null)
      throw new IllegalArgumentException(
          "sort must be one of " + new java.util.TreeSet<>(SORTABLE.keySet()));
    return Sort.by(path).and(Sort.by(Quote::getId));
  }

  static void run() {
    try (var context = App.start()) {
      var quotes = context.getBean(Quotes.class);
      var some = new Filter("HKG", List.of("SIN", "BKK"), LocalDate.of(2031, 7, 3));
      var none = new Filter(null, null, null);
      show("P4 Specification, three conditions", () -> ids(quotes.findAll(old(some))));
      show("P4 PredicateSpecification, three conditions", () -> ids(quotes.findAll(now(some))));
      show("P4 Specification, nothing given", () -> quotes.findAll(old(none)).size() + " quotes");
      show(
          "P4 PredicateSpecification, nothing given",
          () -> quotes.findAll(now(none)).size() + " quotes");
      show(
          "P4 Specification.where((Specification) null)",
          () -> quotes.findAll(Specification.where((Specification<Quote>) null)).size());
      show(
          "P4 PredicateSpecification.where(null)",
          () -> quotes.findAll(PredicateSpecification.<Quote>where(null)).size());
      show(
          "P4 findAll((PredicateSpecification) null)",
          () -> quotes.findAll((PredicateSpecification<Quote>) null).size());
      show(
          "P4 findAll((Specification) null)",
          () -> quotes.findAll((Specification<Quote>) null).size());
      show(
          "P4 findAll((Specification) null, page)",
          () ->
              quotes
                  .findAll((Specification<Quote>) null, PageRequest.of(0, 20))
                  .getTotalElements());
      show("P4 in (empty list)", () -> quotes.findAll(destinations(List.of())).size() + " quotes");
      show(
          "P4 a condition on offers, asked for offers",
          () ->
              context.getBean(Offers.class).findAll(cheaperThan(new BigDecimal(200))).size()
                  + " offers");
      show(
          "P4 the same condition inside exists",
          () -> ids(quotes.findAll(hasOffer(cheaperThan(new BigDecimal(200))))));

      for (var input :
          List.of("departDate", "nosuch", "id; drop table quote", "length(origin)", "offers.price"))
        show(
            "P5 Sort.by(\"" + input + "\")",
            () -> ids(quotes.findAll(Specification.unrestricted(), Sort.by(input))));
      show(
          "P5 Sort.by(Offer::getPrice), a getter of the wrong entity",
          () -> ids(quotes.findAll(Specification.unrestricted(), Sort.by(Offer::getPrice))));
      show(
          "P5 JpaSort.unsafe(\"length(origin)\")",
          () ->
              ids(quotes.findAll(Specification.unrestricted(), JpaSort.unsafe("length(origin)"))));
      show(
          "P5 JpaSort.unsafe(\"id; drop table quote\")",
          () ->
              ids(
                  quotes.findAll(
                      Specification.unrestricted(), JpaSort.unsafe("id; drop table quote"))));
      show(
          "P5 allowed names only: \"date\"",
          () -> ids(quotes.findAll(Specification.unrestricted(), sort("date"))));
      show(
          "P5 allowed names only: \"offers.price\"",
          () -> ids(quotes.findAll(Specification.unrestricted(), sort("offers.price"))));
    }
  }

  static List<Long> ids(List<Quote> quotes) {
    return quotes.stream().map(Quote::getId).toList();
  }
}
