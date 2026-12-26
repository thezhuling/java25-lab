package lab.modern.store;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "quote_offer")
@Getter
@Setter
class OfferRow {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY)
    private QuoteRow quote;
    private String supplier;
    private String flightNo;
    private String carrier;
    private String cabin;
    private BigDecimal price;
    private String currency;
    private String baggage;
    private LocalDateTime departAt;
    private Date validUntil;
}
