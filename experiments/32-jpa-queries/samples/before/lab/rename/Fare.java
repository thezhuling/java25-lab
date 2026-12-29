package lab.rename;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.math.BigDecimal;

@Entity
public class Fare {
    @Id
    private Long id;
    private String carrier;
    @Column(name = "price")
    private BigDecimal price;

    protected Fare() { }

    public Fare(long id, String carrier, BigDecimal price) {
        this.id = id;
        this.carrier = carrier;
        this.price = price;
    }

    public Long getId() { return id; }

    public String getCarrier() { return carrier; }

    public BigDecimal getPrice() { return price; }
}
