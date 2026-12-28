package lab.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** No version attribute, although the table has the column. */
@Entity
@Getter
@Setter
class Fare {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String route;
    private BigDecimal price;
    private String note;
    @OneToMany(mappedBy = "fare")
    private List<Offer> offers = new ArrayList<>();
}
