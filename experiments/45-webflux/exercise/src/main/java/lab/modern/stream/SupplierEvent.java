package lab.modern.stream;

import java.util.List;
import lab.modern.model.Offer;
import lab.modern.model.SupplierStatus;

/** Data of the event named "supplier", one for each supplier, also when it failed. */
public record SupplierEvent(SupplierStatus supplier, List<Offer> offers) {}
