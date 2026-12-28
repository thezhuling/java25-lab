package lab.orm.probe;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;

@Entity
@Table(name = "quote_offer")
public class ProbeOffer {
    @Id
    Long id;
    BigDecimal price;
}
