package lab.rename;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;
import org.springframework.context.ApplicationContext;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

interface Fares extends JpaRepository<Fare, Long>, JpaSpecificationExecutor<Fare> {
    @Query(nativeQuery = true, value = "select * from fare where price < ?1")
    List<Fare> cheap(BigDecimal max);
}

public class Use implements Function<ApplicationContext, List<Fare>> {
    @Override
    public List<Fare> apply(ApplicationContext context) {
        var fares = context.getBean(Fares.class);
        fares.saveAll(List.of(new Fare(1, "CX", new BigDecimal(900)), new Fare(2, "SQ", new BigDecimal(700))));
        return fares.cheap(new BigDecimal(800));
    }
}
