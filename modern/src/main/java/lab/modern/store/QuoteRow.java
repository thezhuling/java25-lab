package lab.modern.store;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "quote")
@Getter
@Setter
class QuoteRow {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "origin")
    private String from;
    @Column(name = "destination")
    private String to;
    private LocalDate departDate;
    private int adults;
    @OneToMany(mappedBy = "quote", cascade = CascadeType.PERSIST)
    @OrderBy("id")
    private List<OfferRow> offers = new ArrayList<>();
}
