package lab.modern.supplier;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import lab.modern.model.Offer;
import lab.modern.model.SupplierResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** The gateway of modern, only the read timeout became a property. */
@Slf4j
@Component
public class SupplierGateway {
  private final RestClient http;

  public SupplierGateway(
      RestClient.Builder builder,
      @Value("${supplier.url}") String url,
      @Value("${supplier.read-timeout}") Duration readTimeout) {
    var client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1))
            .build();
    var factory = new JdkClientHttpRequestFactory(client);
    factory.setReadTimeout(readTimeout);
    this.http = builder.baseUrl(url).requestFactory(factory).build();
  }

  public SupplierResult alpha(String from, String to, String date) {
    return guard(
        "alpha",
        () -> get("/alpha/search", from, to, date, SupplierBodies.AlphaBody.class).getOffers());
  }

  public SupplierResult beta(String from, String to, String date) {
    return guard(
        "beta",
        () ->
            get("/beta/search", from, to, date, SupplierBodies.BetaBody.class).getItems().stream()
                .map(SupplierBodies.BetaItem::toOffer)
                .toList());
  }

  public SupplierResult gamma(String from, String to, String date) {
    return guard(
        "gamma",
        () ->
            GammaXml.parse(
                http.post()
                    .uri("/gamma/soap")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(GammaXml.request(from, to, date))
                    .retrieve()
                    .body(byte[].class)));
  }

  private <T> T get(String path, String from, String to, String date, Class<T> type) {
    return http.get()
        .uri(path + "?from={from}&to={to}&date={date}", from, to, date)
        .retrieve()
        .body(type);
  }

  private SupplierResult guard(String name, Callable<List<Offer>> call) {
    try {
      List<Offer> offers = call.call().stream().map(o -> o.withSupplier(name)).toList();
      return offers.isEmpty()
          ? new SupplierResult.NoOffers(name)
          : new SupplierResult.Priced(name, offers);
    } catch (Exception e) {
      return switch (e) {
        case HttpClientErrorException.TooManyRequests _ -> {
          log.debug("{} rate limited", name, e);
          yield new SupplierResult.RateLimited(name);
        }

        case ResourceAccessException r when r.getCause() instanceof HttpTimeoutException -> {
          log.warn("{} timed out", name);
          yield new SupplierResult.Timeout(name);
        }
        default -> {
          log.debug("{} failed", name, e);
          yield new SupplierResult.Failed(name, e.toString());
        }
      };
    }
  }
}
