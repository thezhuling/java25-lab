package lab.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;

/** The same table as Fare, plus the version. */
@Entity
@Table(name = "fare")
@Getter
@Setter
class VersionedFare {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String route;
    private BigDecimal price;
    private String note;
    @Version
    private Integer version;
}
