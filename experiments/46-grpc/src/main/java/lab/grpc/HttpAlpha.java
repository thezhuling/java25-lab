package lab.grpc;

import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import lab.grpc.model.Offer;
import lab.grpc.model.SupplierResult;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** The old version: the alpha part of SupplierGateway in modern. */
class HttpAlpha {
  record Body(List<Offer> offers) {}

  private final RestClient http;

  HttpAlpha(String url, Duration timeout) {
    var factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build());
    factory.setReadTimeout(timeout);
    http = RestClient.builder().baseUrl(url).requestFactory(factory).build();
  }

  SupplierResult search(String from, String to, String date) {
    try {
      var offers =
          http
              .get()
              .uri("/alpha/search?from={from}&to={to}&date={date}", from, to, date)
              .retrieve()
              .body(Body.class)
              .offers()
              .stream()
              .map(o -> o.withSupplier("alpha"))
              .toList();
      return offers.isEmpty()
          ? new SupplierResult.NoOffers("alpha")
          : new SupplierResult.Priced("alpha", offers);
    } catch (HttpClientErrorException.TooManyRequests e) {
      return new SupplierResult.RateLimited("alpha");
    } catch (ResourceAccessException e) {
      return e.getCause() instanceof HttpTimeoutException
          ? new SupplierResult.Timeout("alpha")
          : new SupplierResult.Failed("alpha", e.toString());
    } catch (RuntimeException e) {
      return new SupplierResult.Failed("alpha", e.toString());
    }
  }
}
