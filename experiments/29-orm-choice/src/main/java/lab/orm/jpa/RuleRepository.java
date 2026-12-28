package lab.orm.jpa;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

interface RuleRepository extends JpaRepository<RuleEntity, Long> {
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    Optional<RuleEntity> findById(Long id);
}
