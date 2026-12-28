package lab.orm.datajdbc;

import java.util.Optional;
import lab.orm.model.Rule;
import org.springframework.data.repository.CrudRepository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

interface RuleRepository extends CrudRepository<Rule, Long> {
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    Optional<Rule> findById(Long id);
}
