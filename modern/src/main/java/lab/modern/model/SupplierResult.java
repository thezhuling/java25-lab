package lab.modern.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import lombok.Data;

@Data
public class SupplierResult {
    private String name;
    /** OK, NO_OFFERS, RATE_LIMITED or FAILED. */
    private String status;
    @JsonIgnore
    private List<Offer> offers;

    public static SupplierResult of(String name, String status, List<Offer> offers) {
        SupplierResult r = new SupplierResult();
        r.name = name;
        r.status = status;
        r.offers = offers;
        return r;
    }
}
