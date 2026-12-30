package lab.ecosystem;

import com.alibaba.cloud.nacos.NacosConfigManager;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.registry.ImportHttpServices;

/** A service with its configuration and its registration in Nacos, driven through stdin. */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableConfigurationProperties({
  Limits.Plain.class,
  Limits.Immutable.class,
  Limits.BehindInterface.class,
  Limits.AskEveryTime.class
})
@Import({
  Limits.PlainValue.class,
  Limits.RefreshedValue.class,
  NacosApp.Consumer.class,
  NacosApp.Provider.class,
  NacosApp.DefaultProxy.class,
  NacosApp.WithMutable.class
})
@ImportHttpServices(group = "quotes", types = NacosApp.Quotes.class)
public class NacosApp {
  public interface Quotes {
    @GetExchange("/port")
    String port();
  }

  @RestController
  static class Provider {
    private final Environment environment;

    Provider(Environment environment) {
      this.environment = environment;
    }

    @GetMapping("/port")
    String port() {
      return environment.getProperty("local.server.port");
    }
  }

  /** Can be left out: does it matter to the others whether this one can be bound? */
  @Configuration
  @ConditionalOnProperty(name = "lab.mutable", matchIfMissing = true)
  @EnableConfigurationProperties(Limits.Mutable.class)
  static class WithMutable {}

  @Configuration
  @ConditionalOnProperty("lab.default-proxy")
  @EnableConfigurationProperties(Limits.DefaultProxy.class)
  static class DefaultProxy {}

  /** An ordinary singleton: everything is injected once, at startup. */
  static class Consumer {
    final LinkedHashMap<String, Supplier<Object>> values = new LinkedHashMap<>();

    Consumer(
        Environment environment,
        Limits.PlainValue plainValue,
        Limits.RefreshedValue refreshedValue,
        ObjectProvider<Limits.Mutable> mutables,
        Limits.Plain plain,
        Limits.Immutable immutable,
        Limits.Limit behindInterface,
        ObjectProvider<Limits.AskEveryTime> askEveryTime) {
      values.put("Environment", () -> environment.getProperty("lab.limit"));
      values.put("@Value", () -> plainValue.limit);
      values.put("@RefreshScope+@Value", refreshedValue::limit);
      var mutable = mutables.getIfAvailable();
      if (mutable != null) values.put("mutable class", mutable::getLimit);
      values.put("record", plain::limit);
      values.put("@RefreshScope+immutable class", immutable::limit);
      values.put("@RefreshScope+record behind interface", behindInterface::limit);
      values.put("record from ObjectProvider", () -> askEveryTime.getObject().limit());
    }

    Object read(String name) {
      try {
        return values.get(name).get();
      } catch (RuntimeException e) {
        return "threw " + e.getClass().getSimpleName();
      }
    }
  }

  public static void main(String[] args) throws Exception {
    ConfigurableApplicationContext context;
    try {
      context = SpringApplication.run(NacosApp.class, args);
    } catch (Throwable e) {
      Commands.answer("FAILED " + e.getClass().getSimpleName() + " / " + Report.reason(e));
      System.exit(1);
      return;
    }
    Commands.answer("READY " + context.getEnvironment().getProperty("local.server.port"));
    var consumer = context.getBean(Consumer.class);
    Commands.serve((command, argument) ->
        switch (command) {
          case "value" -> consumer.read(argument);
          case "values" -> {
            var all = new LinkedHashMap<String, Object>();
            consumer.values.keySet().forEach(name -> all.put(name, consumer.read(name)));
            yield all;
          }
          case "read" ->
              // past the Environment, straight to the client
              Report.oneLine(
                  String.valueOf(
                      context
                          .getBean(NacosConfigManager.class)
                          .getConfigService()
                          .getConfig("lesson42.yaml", NacosTool.GROUP, 3000)));
          case "instances" -> context.getBean(DiscoveryClient.class).getInstances(argument).size();
          case "call" -> {
            var answers = new TreeMap<String, Integer>();
            for (int i = 0; i < Integer.parseInt(argument); i++) {
              String answer;
              try {
                answer = context.getBean(Quotes.class).port();
              } catch (RuntimeException e) {
                answer = e.getClass().getSimpleName();
              }
              answers.merge(answer, 1, Integer::sum);
            }
            yield answers;
          }
          default -> throw new IllegalArgumentException(command);
        });
    context.close();
    System.exit(0);
  }
}
