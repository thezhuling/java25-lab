package lab.compare;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** The same queries written as JPQL. */
interface Jpql extends Queries, Repository<Flight, Long> {
  @Override
  @Query("select f from Flight f where f.flightNo = ?1")
  List<Flight> findByFlightNo(String flightNo);

  @Override
  @Query("select f from Flight f where f.origin = ?1 and f.destination = ?2 and f.departDate = ?3")
  List<Flight> findByOriginAndDestinationAndDepartDate(
      String origin, String destination, LocalDate date);

  @Override
  @Query(
      "select f from Flight f where f.carrier = ?1 and f.departDate = ?2 and f.price <= ?3 order by"
          + " f.price asc")
  List<Flight> findByCarrierAndDepartDateAndPriceLessThanEqualOrderByPriceAsc(
      String carrier, LocalDate date, BigDecimal price);

  @Override
  @Query("select count(f) from Flight f where f.carrier = ?1 and f.departDate = ?2")
  long countByCarrierAndDepartDate(String carrier, LocalDate date);
}
