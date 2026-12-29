package lab.container.ways;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BeanMethodsWay {
  @Bean
  SupplierClient alpha(
      @Value("${suppliers.alpha.url}") String url,
      @Value("${suppliers.alpha.timeout}") Duration timeout,
      Transport transport) {
    return new SupplierClient("alpha", url, timeout, transport);
  }

  @Bean
  SupplierClient beta(
      @Value("${suppliers.beta.url}") String url,
      @Value("${suppliers.beta.timeout}") Duration timeout,
      Transport transport) {
    return new SupplierClient("beta", url, timeout, transport);
  }

  @Bean
  SupplierClient gamma(
      @Value("${suppliers.gamma.url}") String url,
      @Value("${suppliers.gamma.timeout}") Duration timeout,
      Transport transport) {
    return new SupplierClient("gamma", url, timeout, transport);
  }
}
