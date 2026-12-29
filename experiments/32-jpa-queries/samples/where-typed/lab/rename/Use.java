package lab.rename;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;
import org.springframework.context.ApplicationContext;
import org.springframework.data.jpa.criteria.Expressions;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

interface Fares extends JpaRepository<Fare, Long>, JpaSpecificationExecutor<Fare> {
}

public class Use implements Function<ApplicationContext, List<Fare>> {
    @Override
    public List<Fare> apply(ApplicationContext context) {
        var fares = context.getBean(Fares.class);
        fares.saveAll(List.of(new Fare(1, "CX", new BigDecimal(900)), new Fare(2, "SQ", new BigDecimal(700))));
        PredicateSpecification<Fare> cheap = (from, cb) -> cb.lessThan(Expressions.get(from, Fare::getPrice), new BigDecimal(800));
        return fares.findAll(cheap);
    }
}
