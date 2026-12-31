package lab.grpc.model;

import java.util.List;

/** Copied from modern. */
public sealed interface SupplierResult {
  String name();

  record Timeout(String name) implements SupplierResult {}

  record Priced(String name, List<Offer> offers) implements SupplierResult {
    public Priced {
      offers = List.copyOf(offers);
    }
  }

  record NoOffers(String name) implements SupplierResult {}

  record RateLimited(String name) implements SupplierResult {}

  record Failed(String name, String reason) implements SupplierResult {}
}
