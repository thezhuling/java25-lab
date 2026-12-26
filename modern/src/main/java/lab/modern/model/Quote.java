package lab.modern.model;

import java.time.LocalDate;
import java.util.List;
import lombok.Data;

@Data
public class Quote {
    private Long id;
    private String from;
    private String to;
    private LocalDate departDate;
    private int adults;
    private Offer cheapest;
    private List<Offer> offers;
    /** Only filled right after a search; not stored. */
    private List<SupplierResult> suppliers;
}
