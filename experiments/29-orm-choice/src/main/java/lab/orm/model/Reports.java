package lab.orm.model;

import java.time.LocalDate;
import java.util.List;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface Reports {
    /** The three cheapest carriers of every route. */
    @Transactional(propagation = Propagation.SUPPORTS)
    List<RouteRank> topCarriers(LocalDate from, LocalDate to);
}
