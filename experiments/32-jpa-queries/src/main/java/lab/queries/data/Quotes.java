package lab.queries.data;

import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface Quotes extends JpaRepository<Quote, Long>, JpaSpecificationExecutor<Quote> {
    /** One row per offer, only the columns that are needed. */
    record Line(long id, String origin, String flightNo, java.math.BigDecimal price) { }

    @Query("select q from Quote q left join fetch q.offers")
    List<Quote> joinFetch();

    @EntityGraph(attributePaths = "offers")
    @Query("select q from Quote q")
    List<Quote> graph();

    @Query("select q.id, q.origin, o.flightNo, o.price from Quote q join q.offers o")
    List<Line> lines();

    @Query("select q from Quote q left join fetch q.offers")
    Page<Quote> joinFetchPage(Pageable page);

    @EntityGraph(attributePaths = "offers")
    @Query("select q from Quote q")
    Page<Quote> graphPage(Pageable page);

    @Query("select q.id from Quote q")
    Page<Long> ids(Pageable page);

    @EntityGraph(attributePaths = "offers")
    List<Quote> findByIdIn(Collection<Long> ids);
}
