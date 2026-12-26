package lab.legacy.supplier;

import feign.FeignException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import lab.legacy.model.Offer;
import lab.legacy.model.SupplierResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** One method per supplier; every failure becomes a status string. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SupplierGateway {
    private final JsonSuppliers.Alpha alpha;
    private final JsonSuppliers.Beta beta;
    private final JsonSuppliers.Gamma gamma;

    public SupplierResult alpha(String from, String to, String date) {
        return guard("alpha", () -> alpha.search(from, to, date).getOffers());
    }

    public SupplierResult beta(String from, String to, String date) {
        return guard("beta", () -> beta.search(from, to, date).getItems().stream()
                .map(JsonSuppliers.BetaItem::toOffer).collect(Collectors.toList()));
    }

    public SupplierResult gamma(String from, String to, String date) {
        return guard("gamma", () -> GammaXml.parse(gamma.call(GammaXml.request(from, to, date))));
    }

    private SupplierResult guard(String name, Callable<List<Offer>> call) {
        try {
            List<Offer> offers = call.call();
            offers.forEach(o -> o.setSupplier(name));
            return SupplierResult.of(name, offers.isEmpty() ? "NO_OFFERS" : "OK", offers);
        } catch (Exception e) {
            log.debug("{} failed", name, e);
            boolean limited = e instanceof FeignException && ((FeignException) e).status() == 429;
            return SupplierResult.of(name, limited ? "RATE_LIMITED" : "FAILED", Collections.emptyList());
        }
    }
}
