package lab.queries.data;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;

@Entity
@Table(name = "quote_offer")
public class Offer {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY)
    private Quote quote;
    private String flightNo;
    private BigDecimal price;

    protected Offer() { }

    Offer(Quote quote, String flightNo, BigDecimal price) {
        this.quote = quote;
        this.flightNo = flightNo;
        this.price = price;
    }

    public Long getId() { return id; }
    public Quote getQuote() { return quote; }
    public String getFlightNo() { return flightNo; }
    public BigDecimal getPrice() { return price; }
}
