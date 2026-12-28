package lab.orm.jpa;

import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import lab.orm.model.Filter;
import lab.orm.model.Hit;
import lab.orm.model.Search;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class SearchStore implements Search {
    private final SearchRepository offers;

    @Override
    public List<Hit> find(Filter f) {
        Specification<QuoteOfferEntity> spec = (offer, query, cb) -> {
            var all = new ArrayList<Predicate>();
            if (f.carrier() != null) all.add(cb.equal(offer.get("carrier"), f.carrier()));
            if (f.cabin() != null) all.add(cb.equal(offer.get("cabin"), f.cabin()));
            if (f.maxPrice() != null) all.add(cb.le(offer.get("price"), f.maxPrice()));
            if (!f.suppliers().isEmpty()) all.add(offer.get("supplier").in(f.suppliers()));
            return cb.and(all);
        };
        return offers.findBy(spec, q -> q.as(Hit.class).sortBy(Sort.by("price", "id")).limit(20).all());
    }
}
