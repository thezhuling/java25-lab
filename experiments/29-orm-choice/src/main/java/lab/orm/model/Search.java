package lab.orm.model;

import java.util.List;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface Search {
    /** The 20 cheapest. */
    @Transactional(propagation = Propagation.SUPPORTS)
    List<Hit> find(Filter filter);
}
