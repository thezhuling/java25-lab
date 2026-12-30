package lab.modern;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.stream.Collectors;
import lab.modern.model.Offer;
import lab.modern.model.Quote;
import lab.modern.model.QuoteQuery;
import lab.modern.model.SupplierResult;
import lab.modern.model.SupplierStatus;
import lab.modern.store.QuoteStore;
import lab.modern.supplier.SupplierGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QuoteAggregator {
  private static final Comparator<Offer> BEST_FIRST =
      Comparator.comparing(Offer::price)
          .thenComparing(Offer::supplier)
          .thenComparing(Offer::flightNo);

  private final SupplierGateway gateway;
  private final ExecutorService supplierPool;
  private final QuoteStore store;

  public Quote search(QuoteQuery q) {
    String from = q.from(), to = q.to(), date = q.departDate().toString();
    List<CompletableFuture<SupplierResult>> calls =
        Arrays.asList(
            CompletableFuture.supplyAsync(() -> gateway.alpha(from, to, date), supplierPool),
            CompletableFuture.supplyAsync(() -> gateway.beta(from, to, date), supplierPool),
            CompletableFuture.supplyAsync(() -> gateway.gamma(from, to, date), supplierPool));

    List<SupplierResult> results = calls.stream().map(CompletableFuture::join).toList();

    List<Offer> offers =
        results.stream()
            .flatMap(r -> offersOf(r).stream())
            .sorted(BEST_FIRST)
            .collect(Collectors.toList());

    Offer offer = offers.isEmpty() ? null : offers.getFirst();

    List<SupplierStatus> suppliers = results.stream().map(SupplierStatus::from).toList();

    Quote quote =
        new Quote(
            null, from, to, q.departDate(), Math.max(1, q.adults()), offer, offers, suppliers);
    return store.save(quote);
  }

  private static List<Offer> offersOf(SupplierResult result) {
    return switch (result) {
      case SupplierResult.Priced(_, var offers) -> offers;
      case SupplierResult.NoOffers _,
          SupplierResult.RateLimited _,
          SupplierResult.Failed _,
          SupplierResult.Timeout _ ->
          List.of();
    };
  }
}
