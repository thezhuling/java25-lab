package lab.queries.data;

import jakarta.persistence.EntityManager;
import org.hibernate.Version;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/** Compiled twice: against Boot 4.2 for this JVM, against Boot 4.0 for a second one. */
public class Paging {
  static final String FAIL = "hibernate.query.fail_on_pagination_over_collection_fetch=true";

  public static void main(String[] args) {
    String version = "Hibernate " + Version.getVersionString();
    var page = PageRequest.of(0, 2, Sort.by("id"));
    for (boolean fail : new boolean[] {false, true}) {
      String tail = version + (fail ? ", set to fail" : "") + ": ";
      try (var context =
          App.start(
              fail ? "spring.jpa.properties." + FAIL : "spring.main.lazy-initialization=false")) {
        var quotes = context.getBean(Quotes.class);
        var em = context.getBean(EntityManager.class);
        Watch.show("P7 " + tail + "join fetch, page of 2", () -> text(quotes.joinFetchPage(page)));
        Watch.show("P7 " + tail + "@EntityGraph, page of 2", () -> text(quotes.graphPage(page)));
        Watch.show(
            "P7 " + tail + "join fetch, ordered by a column of the offers, first 2",
            () ->
                em
                    .createQuery(
                        "select q from Quote q join fetch q.offers o order by o.price desc",
                        Quote.class)
                    .setMaxResults(2)
                    .getResultList()
                    .stream()
                    .map(q -> q.getId() + " with " + q.getOffers().size() + " offers")
                    .toList());
      }
    }
  }

  static String text(org.springframework.data.domain.Page<Quote> page) {
    return page.stream().map(q -> q.getId() + " with " + q.getOffers().size() + " offers").toList()
        + " of "
        + page.getTotalElements();
  }
}
