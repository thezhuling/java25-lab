package lab.legacy;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.stream.Collectors;
import lab.legacy.model.Offer;
import lab.legacy.model.Quote;
import lab.legacy.model.QuoteQuery;
import lab.legacy.model.SupplierResult;
import lab.legacy.store.QuoteStore;
import lab.legacy.supplier.SupplierGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QuoteAggregator {
  private static final Comparator<Offer> BEST_FIRST =
      Comparator.comparing(Offer::getPrice)
          .thenComparing(Offer::getSupplier)
          .thenComparing(Offer::getFlightNo);

  private final SupplierGateway gateway;
  private final ExecutorService supplierPool;
  private final QuoteStore store;

  public Quote search(QuoteQuery q) {
    String from = q.getFrom(), to = q.getTo(), date = q.getDepartDate().toString();
    List<CompletableFuture<SupplierResult>> calls =
        Arrays.asList(
            CompletableFuture.supplyAsync(() -> gateway.alpha(from, to, date), supplierPool),
            CompletableFuture.supplyAsync(() -> gateway.beta(from, to, date), supplierPool),
            CompletableFuture.supplyAsync(() -> gateway.gamma(from, to, date), supplierPool));
    List<SupplierResult> results =
        calls.stream().map(CompletableFuture::join).collect(Collectors.toList());

    Quote quote = new Quote();
    quote.setFrom(from);
    quote.setTo(to);
    quote.setDepartDate(q.getDepartDate());
    quote.setAdults(Math.max(1, q.getAdults()));
    quote.setSuppliers(results);
    quote.setOffers(
        results.stream()
            .flatMap(r -> r.getOffers().stream())
            .sorted(BEST_FIRST)
            .collect(Collectors.toList()));
    quote.setCheapest(quote.getOffers().isEmpty() ? null : quote.getOffers().get(0));
    store.save(quote);
    return quote;
  }
}
