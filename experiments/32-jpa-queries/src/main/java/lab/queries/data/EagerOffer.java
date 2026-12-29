package lab.queries.data;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** The same table once more, with the default of @ManyToOne, which is EAGER. */
@Entity
@Table(name = "quote_offer")
public class EagerOffer {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne
    private Quote quote;
    private BigDecimal price;

    public BigDecimal getPrice() { return price; }
}
