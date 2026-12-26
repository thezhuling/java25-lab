package lab.legacy.model;

import java.time.LocalDate;
import lombok.Data;

@Data
public class QuoteQuery {
    private String from;
    private String to;
    private LocalDate departDate;
    /** 0 means "not given" and is treated as 1. */
    private int adults;
}
