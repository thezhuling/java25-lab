package lab.compare;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.ParameterExpression;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * What Spring Data JPA 3.5 does for derived queries, by hand: build each CriteriaQuery once, then
 * create a query from it on every call.
 */
@Component
class Criteria implements Queries {
  private final EntityManager em;
  private final ParameterExpression<String> flightNo, carrier, origin, destination;
  private final ParameterExpression<LocalDate> date;
  private final ParameterExpression<BigDecimal> price;
  private final CriteriaQuery<Flight> byNumber, byRoute, byPrice;
  private final CriteriaQuery<Long> count;

  Criteria(EntityManager em) {
    this.em = em;
    var b = em.getCriteriaBuilder();
    flightNo = b.parameter(String.class);
    carrier = b.parameter(String.class);
    origin = b.parameter(String.class);
    destination = b.parameter(String.class);
    date = b.parameter(LocalDate.class);
    price = b.parameter(BigDecimal.class);

    byNumber = b.createQuery(Flight.class);
    var f = byNumber.from(Flight.class);
    byNumber.select(f).where(b.equal(f.get("flightNo"), flightNo));

    byRoute = b.createQuery(Flight.class);
    f = byRoute.from(Flight.class);
    byRoute
        .select(f)
        .where(
            b.equal(f.get("origin"), origin),
            b.equal(f.get("destination"), destination),
            b.equal(f.get("departDate"), date));

    byPrice = b.createQuery(Flight.class);
    f = byPrice.from(Flight.class);
    byPrice
        .select(f)
        .where(
            b.equal(f.get("carrier"), carrier),
            b.equal(f.get("departDate"), date),
            b.lessThanOrEqualTo(f.get("price"), price))
        .orderBy(b.asc(f.get("price")));

    count = b.createQuery(Long.class);
    f = count.from(Flight.class);
    count
        .select(b.count(f))
        .where(b.equal(f.get("carrier"), carrier), b.equal(f.get("departDate"), date));
  }

  @Override
  public List<Flight> findByFlightNo(String n) {
    return em.createQuery(byNumber).setParameter(flightNo, n).getResultList();
  }

  @Override
  public List<Flight> findByOriginAndDestinationAndDepartDate(String o, String d, LocalDate day) {
    return em.createQuery(byRoute)
        .setParameter(origin, o)
        .setParameter(destination, d)
        .setParameter(date, day)
        .getResultList();
  }

  @Override
  public List<Flight> findByCarrierAndDepartDateAndPriceLessThanEqualOrderByPriceAsc(
      String c, LocalDate day, BigDecimal max) {
    return em.createQuery(byPrice)
        .setParameter(carrier, c)
        .setParameter(date, day)
        .setParameter(price, max)
        .getResultList();
  }

  @Override
  public long countByCarrierAndDepartDate(String c, LocalDate day) {
    return em.createQuery(count).setParameter(carrier, c).setParameter(date, day).getSingleResult();
  }
}
