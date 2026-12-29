package lab.queries;

import static lab.queries.Conditions.ids;
import static lab.queries.data.Watch.show;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.JoinType;
import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.queries.data.App;
import lab.queries.data.EagerOffer;
import lab.queries.data.Offer;
import lab.queries.data.Quote;
import lab.queries.data.Quotes;
import org.springframework.context.ApplicationContext;
import org.springframework.data.core.PropertyReference;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.criteria.Expressions;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class Fetching {
  static final int QUOTES = 10;

  record Head(Long id, String origin) {}

  static void run() {
    try (var context = App.start()) {
      var quotes = context.getBean(Quotes.class);
      System.out.println("P6 expected: 1 + " + QUOTES + " SQL");
      read(context, "P6 findAll, then the offers of each quote", quotes::findAll);
      System.out.println("\nP6 expected: 1 SQL each");
      read(context, "P6 join fetch", quotes::joinFetch);
      read(context, "P6 @EntityGraph", quotes::graph);
      show(
          "P6 record projection",
          () -> {
            var lines = quotes.lines();
            return lines.size() + " lines, first " + lines.getFirst();
          });
      System.out.println("\nP6 expected: 1 + " + QUOTES + " SQL, nobody touches the quotes");
      show(
          "P6 @ManyToOne left at its default, EAGER",
          () ->
              context
                      .getBean(EntityManager.class)
                      .createQuery("select o from EagerOffer o", EagerOffer.class)
                      .getResultList()
                      .size()
                  + " offers");
    }
    for (int size : List.of(4, 50)) {
      System.out.println("\nP6 expected: 1 + " + Math.ceilDiv(QUOTES, size) + " SQL");
      try (var context =
          App.start("spring.jpa.properties.hibernate.default_batch_fetch_size=" + size)) {
        read(
            context, "P6 default_batch_fetch_size=" + size, context.getBean(Quotes.class)::findAll);
      }
    }
  }

  static void read(
      ApplicationContext context, String what, java.util.function.Supplier<List<Quote>> query) {
    show(
        what,
        () ->
            inTransaction(
                context,
                _ -> {
                  var list = query.get();
                  return list.size()
                      + " quotes, "
                      + list.stream().mapToInt(q -> q.getOffers().size()).sum()
                      + " offers";
                }));
  }

  static <T> T inTransaction(ApplicationContext context, Function<EntityManager, T> work) {
    return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .execute(_ -> work.apply(context.getBean(EntityManager.class)));
  }

  static void traps() {
    try (var context = App.start()) {
      var quotes = context.getBean(Quotes.class);
      show(
          "P8 1 join fetch, is a quote returned three times",
          () -> quotes.joinFetch().size() + " quotes");
      show(
          "P8 2 join fetch of two Lists",
          () ->
              jpql(
                  context,
                  "select q from Quote q left join fetch q.offers left join fetch q.remarks",
                  Quote::getOffers));
      show(
          "P8 3 join fetch of a List and a Set",
          () ->
              jpql(
                  context,
                  "select q from Quote q left join fetch q.offers left join fetch q.tags",
                  Quote::getOffers));

      var cheap = new BigDecimal(225); // all 3 offers of quote 1, 2 of quote 2
      var page = PageRequest.of(0, 2, Sort.by(Quote::getId));
      PredicateSpecification<Quote> join =
          (q, cb) ->
              Conditions.cheaperThan(cheap)
                  .toPredicate(Expressions.join(q, PropertyReference.ofMany(Quote::getOffers)), cb);
      System.out.println("\nP8 4 has a cheap offer: only quotes 1 and 2, with 3 and 2 such offers");
      show("P8 4 plain join, no page", () -> ids(quotes.findAll(join)));
      show("P8 4 plain join, count", () -> quotes.count(join));
      show(
          "P8 4 plain join, record projection",
          () -> quotes.findBy(join, q -> q.as(Head.class).all()));
      show(
          "P8 4 plain join, page of 2",
          () -> text(quotes.findAll(Specification.where(join), page)));
      show(
          "P8 4 plain join, page of 1",
          () ->
              text(
                  quotes.findAll(
                      Specification.where(join), PageRequest.of(0, 1, Sort.by(Quote::getId)))));
      show(
          "P8 4 exists, page of 2",
          () -> text(quotes.findAll(Conditions.hasOffer(Conditions.cheaperThan(cheap)), page)));
      show(
          "P8 5 a condition on the fetched collection",
          () ->
              jpql(
                  context,
                  "select q from Quote q join fetch q.offers o where o.price < 225",
                  Quote::getOffers));

      for (int size : List.of(2, 5)) {
        show(
            "P8 6 first the ids, then the quotes, page of " + size,
            () -> {
              var ids =
                  quotes.ids(
                      PageRequest.of(
                          0,
                          size,
                          Sort.by(Quote::getDepartDate).descending().and(Sort.by(Quote::getId))));
              if (ids.isEmpty()) return List.of();
              // "in" does not keep the order of the ids
              var byId =
                  quotes.findByIdIn(ids.getContent()).stream()
                      .collect(Collectors.toMap(Quote::getId, q -> q));
              return ids(ids.map(byId::get).getContent()) + " of " + ids.getTotalElements();
            });
      }
      show(
          "P8 more: dynamic condition, project(Quote::getOffers), page of 2",
          () ->
              Fetching.inTransaction(
                  context,
                  _ -> {
                    var found =
                        quotes.findBy(
                            Conditions.origin("HKG"),
                            q ->
                                q.sortBy(Sort.by(Quote::getId))
                                    .project(Quote::getOffers)
                                    .page(PageRequest.of(0, 2)));
                    return text(found)
                        + ", offers "
                        + found.stream().map(q -> q.getOffers().size()).toList();
                  }));
      show(
          "P8 more: dynamic condition, record projection, page of 2",
          () ->
              quotes
                  .findBy(
                      Conditions.origin("HKG"),
                      q ->
                          q.sortBy(Sort.by(Quote::getId)).as(Head.class).page(PageRequest.of(0, 2)))
                  .getContent());
      Specification<Quote> fetching =
          (q, _, _) -> {
            q.fetch("offers", JoinType.LEFT);
            return null;
          };
      show(
          "P8 more: root.fetch inside a Specification, asked for a page",
          () -> text(quotes.findAll(fetching, page)));
    }
  }

  static String jpql(ApplicationContext context, String jpql, Function<Quote, List<Offer>> offers) {
    var list = context.getBean(EntityManager.class).createQuery(jpql, Quote.class).getResultList();
    return list.size()
        + " quotes, offers of the first two: "
        + list.stream()
            .limit(2)
            .map(q -> offers.apply(q).stream().map(Offer::getFlightNo).toList())
            .toList();
  }

  static String text(Page<Quote> page) {
    return ids(page.getContent()) + " of " + page.getTotalElements();
  }
}
