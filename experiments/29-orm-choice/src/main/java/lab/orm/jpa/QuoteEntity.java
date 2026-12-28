package lab.orm.jpa;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lab.orm.model.Quote;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "quote")
@Getter
@Setter
class QuoteEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String origin;
    private String destination;
    private LocalDate departDate;
    private int adults;
    @OneToMany(mappedBy = "quote", cascade = CascadeType.PERSIST)
    private List<QuoteOfferEntity> offers = new ArrayList<>();

    static QuoteEntity of(Quote quote) {
        var e = new QuoteEntity();
        e.origin = quote.origin();
        e.destination = quote.destination();
        e.departDate = quote.departDate();
        e.adults = quote.adults();
        quote.offers().forEach(offer -> e.offers.add(QuoteOfferEntity.of(offer, e)));
        return e;
    }

    Quote toQuote() {
        return new Quote(id, origin, destination, departDate, adults, offers.stream().map(QuoteOfferEntity::toOffer).collect(Collectors.toSet()));
    }
}
