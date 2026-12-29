package lab.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/** One settings record per case, all under the prefix shop. */
class Records {
  record Timeouts(@DefaultValue("1s") Duration connect, @DefaultValue("2s") Duration read) {}

  record Limits(@DefaultValue("10") @Min(1) int burst) {}

  @ConfigurationProperties("shop")
  record PlainSettings(
      String url, int maxConcurrency, Timeouts timeouts, @DefaultValue Timeouts filled) {}

  @Validated
  @ConfigurationProperties("shop")
  record CheckedSettings(
      @NotBlank String url,
      @DefaultValue("48") @Min(1) int maxConcurrency,
      @DefaultValue Limits limits) {}

  @Validated
  @ConfigurationProperties("shop")
  record CascadingSettings(
      @NotBlank String url,
      @DefaultValue("48") @Min(1) int maxConcurrency,
      @DefaultValue @Valid Limits limits) {}

  @ConfigurationProperties(prefix = "shop", ignoreUnknownFields = false)
  record StrictSettings(@DefaultValue("48") int maxConcurrency) {}

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(PlainSettings.class)
  static class Plain {}

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(CheckedSettings.class)
  static class Checked {}

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(CascadingSettings.class)
  static class Cascading {}

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(StrictSettings.class)
  static class Strict {}

  static void run(String... args) throws Exception {
    var config = Class.forName(Records.class.getName() + "$" + args[0]);
    try (var context =
        PropertiesApp.application(config).run(Arrays.copyOfRange(args, 1, args.length))) {
      System.out.println(
          "R "
              + context
                  .getBeansWithAnnotation(ConfigurationProperties.class)
                  .values()
                  .iterator()
                  .next());
    }
  }
}
