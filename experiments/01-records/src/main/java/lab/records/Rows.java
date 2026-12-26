package lab.records;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface Rows extends JpaRepository<OfferRow, Long> {
    record PriceView(String flightNo, BigDecimal price) {}

    /** Derived query, the record is only named as the return type. */
    List<PriceView> findBySupplier(String supplier);

    /** JPQL without "select new". */
    @Query("select o.flightNo, o.price from OfferRow o where o.supplier = ?1")
    List<PriceView> pricesOf(String supplier);
}
