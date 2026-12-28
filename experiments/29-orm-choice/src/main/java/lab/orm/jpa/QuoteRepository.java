package lab.orm.jpa;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface QuoteRepository extends JpaRepository<QuoteEntity, Long> {
    @Query("select q from QuoteEntity q left join fetch q.offers where q.id = :id")
    Optional<QuoteEntity> findWithOffers(long id);
}
