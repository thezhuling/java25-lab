package lab.mix.data;

import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface Fares extends JpaRepository<Fare, Long> {
  @Query("select f from Fare f where f.id = ?1")
  Fare load(long id);

  @Query("select f.price from Fare f where f.id = ?1")
  BigDecimal price(long id);
}
