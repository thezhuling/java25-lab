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
    private BigDecimal amount;

    protected Fare() { }

    public Fare(long id, String carrier, BigDecimal price) {
        this.id = id;
        this.carrier = carrier;
        this.amount = price;
    }

    public Long getId() { return id; }

    public String getCarrier() { return carrier; }

    public BigDecimal getAmount() { return amount; }
}
