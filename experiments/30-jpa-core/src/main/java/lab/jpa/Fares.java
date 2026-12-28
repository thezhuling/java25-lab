package lab.jpa;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface Fares extends JpaRepository<Fare, Long> {
    @Query("select count(f) from Fare f")
    long countFares();

    @Query("select count(o) from Offer o")
    long countOffers();

    @Query(value = "select count(*) from offer", nativeQuery = true)
    long countOffersNative();
}
