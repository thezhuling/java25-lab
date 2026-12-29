package lab.data;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Only one difference: findById joins a transaction, but does not start one. */
interface FastFares extends JpaRepository<Fare, Long> {
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    Optional<Fare> findById(Long id);
}
