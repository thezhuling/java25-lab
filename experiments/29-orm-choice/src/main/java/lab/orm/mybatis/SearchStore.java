package lab.orm.mybatis;

import java.util.List;
import lab.orm.model.Filter;
import lab.orm.model.Hit;
import lab.orm.model.Search;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class SearchStore implements Search {
    private final SearchMapper offers;

    @Override
    public List<Hit> find(Filter filter) {
        return offers.find(filter);
    }
}
