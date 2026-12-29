package lab.data;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface Fares extends JpaRepository<Fare, Long> {
    Optional<Fare> findByCode(String code);

    @Query("select f from Fare f where f.code = ?1")
    Optional<Fare> written(String code);

    Page<Fare> findByCarrier(String carrier, Pageable page);

    Slice<Fare> findSliceByCarrier(String carrier, Pageable page);

    long deleteByCarrier(String carrier);

    @Modifying
    @Query("delete from Fare f where f.carrier = ?1")
    int remove(String carrier);
}
