package lab.modern.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;

public record SupplierResult(String name, String status, @JsonIgnore List<Offer> offers) {

  public SupplierResult {
    offers = List.copyOf(offers);
  }

  public static SupplierResult of(String name, String status, List<Offer> offers) {
    return new SupplierResult(name, status, offers);
  }
}
