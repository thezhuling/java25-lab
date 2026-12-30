package lab.modern.model;

public record SupplierStatus(String name, String status) {

  public static SupplierStatus from(SupplierResult result) {
    String status =
        switch (result) {
          case SupplierResult.Priced _ -> "OK";
          case SupplierResult.NoOffers _ -> "NO_OFFERS";
          case SupplierResult.RateLimited _ -> "RATE_LIMITED";
          case SupplierResult.Failed _ -> "FAILED";
          case SupplierResult.Timeout _ -> "FAILED";
        };
    return new SupplierStatus(result.name(), status);
  }
}
