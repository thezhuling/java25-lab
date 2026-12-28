package lab.orm.datajdbc;

import java.util.List;
import lab.orm.model.Filter;
import lab.orm.model.Hit;
import lab.orm.model.Search;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class SearchStore implements Search {
    private final JdbcAggregateTemplate template;

    @Override
    public List<Hit> find(Filter f) {
        var where = Criteria.empty();
        if (f.carrier() != null) where = where.and("carrier").is(f.carrier());
        if (f.cabin() != null) where = where.and("cabin").is(f.cabin());
        if (f.maxPrice() != null) where = where.and("price").lessThanOrEquals(f.maxPrice());
        if (!f.suppliers().isEmpty()) where = where.and("supplier").in(f.suppliers());
        return template.findAll(Query.query(where).sort(Sort.by("price", "id")).limit(20), Hit.class);
    }
}
