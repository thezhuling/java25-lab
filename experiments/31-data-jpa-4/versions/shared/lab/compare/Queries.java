package lab.compare;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The four queries that every variant has to answer. */
public interface Queries {
  List<Flight> findByFlightNo(String flightNo);

  List<Flight> findByOriginAndDestinationAndDepartDate(
      String origin, String destination, LocalDate date);

  List<Flight> findByCarrierAndDepartDateAndPriceLessThanEqualOrderByPriceAsc(
      String carrier, LocalDate date, BigDecimal price);

  long countByCarrierAndDepartDate(String carrier, LocalDate date);
}
