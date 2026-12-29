package lab.container.ways;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;

@Configuration(proxyBeanMethods = false)
@Import(ImportBeanDefinitionRegistrarWay.Registrar.class)
public class ImportBeanDefinitionRegistrarWay {
  static class Registrar implements ImportBeanDefinitionRegistrar {
    private final Environment env;
    private final BeanFactory beans;

    Registrar(Environment env, BeanFactory beans) {
      this.env = env;
      this.beans = beans;
    }

    @Override
    public void registerBeanDefinitions(
        AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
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
}
