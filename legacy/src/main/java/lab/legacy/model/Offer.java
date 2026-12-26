package lab.legacy.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;
import lombok.Data;

@Data
public class Offer {
    private String supplier;
    private String flightNo;
    private String carrier;
    private String cabin;
    private BigDecimal price;
    private String currency;
    private String baggage;
    private LocalDateTime departAt;
    /** java.util.Date on purpose: old code is full of it. */
    private Date validUntil;
}
