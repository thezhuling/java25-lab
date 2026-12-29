package lab.container.ways;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class RegistryPostProcessorWay {
  @Bean
  static BeanDefinitionRegistryPostProcessor supplierClients(Environment env, BeanFactory beans) {
    return registry ->
        Settings.all(env)
            .forEach((name, s) ->
                registry.registerBeanDefinition(
                    name,
                    BeanDefinitionBuilder.genericBeanDefinition(
                            SupplierClient.class,
                            () ->
                                new SupplierClient(
                                    name, s.url(), s.timeout(), beans.getBean(Transport.class)))
                        .getBeanDefinition()));
  }
}
