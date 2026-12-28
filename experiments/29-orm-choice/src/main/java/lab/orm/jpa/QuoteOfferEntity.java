package lab.orm.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lab.orm.model.Offer;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "quote_offer")
@Getter
@Setter
class QuoteOfferEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY)
    private QuoteEntity quote;
    private String supplier;
    private String flightNo;
    private String carrier;
    private String cabin;
    private BigDecimal price;
    private LocalDateTime departAt;

    static QuoteOfferEntity of(Offer offer, QuoteEntity quote) {
        var e = new QuoteOfferEntity();
        e.quote = quote;
        e.supplier = offer.supplier();
        e.flightNo = offer.flightNo();
        e.carrier = offer.carrier();
        e.cabin = offer.cabin();
        e.price = offer.price();
        e.departAt = offer.departAt();
        return e;
    }

    Offer toOffer() {
        return new Offer(id, supplier, flightNo, carrier, cabin, price, departAt);
    }
}
