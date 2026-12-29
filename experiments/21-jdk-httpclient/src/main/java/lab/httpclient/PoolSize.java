package lab.httpclient;

import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Apache has two limits, and the smaller one wins. Boot has no properties for them. */
@Configuration(proxyBeanMethods = false)
class PoolSize {
  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<HttpComponentsClientHttpRequestFactoryBuilder>
      bothLimits() {
    return builder ->
        builder.withConnectionManagerCustomizer(pool -> {
          pool.setMaxConnPerRoute(Integer.getInteger("lab.route"));
          if (Integer.getInteger("lab.total") != null)
            pool.setMaxConnTotal(Integer.getInteger("lab.total"));
        });
  }
}
