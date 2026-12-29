package lab.container.ways;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@Import(BeanRegistrarWay.Registrar.class)
public class BeanRegistrarWay {
  static class Registrar implements BeanRegistrar {
    @Override
    public void register(BeanRegistry registry, Environment env) {
      Settings.all(env)
          .forEach((name, s) ->
              registry.registerBean(
                  name,
                  SupplierClient.class,
                  spec ->
                      spec.supplier(ctx ->
                          new SupplierClient(
                              name, s.url(), s.timeout(), ctx.bean(Transport.class)))));
    }
  }
}
