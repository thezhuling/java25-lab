package lab.container;

import jakarta.annotation.Priority;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/** Section 2: who gets injected when several beans have the type. */
class Candidates {
  static final List<String> CREATED = new ArrayList<>();

  record Rates(String name) {
    Rates {
      CREATED.add(name);
    }
  }

  // injection points. The parameter name of the first one is not the name of any bean.
  record Neutral(Rates anyRates) {}

  record NamedMain(Rates main) {}

  record NamedBackup(Rates backup) {}

  record Qualified(@Qualifier("backup") Rates anyRates) {}

  record All(List<Rates> anyRates) {}

  static void run() {
    Kit.section("2 (required) @Fallback, @Primary, @ConditionalOnMissingBean");
    System.out.printf(
        "%-5s %-42s %-10s %-10s %-10s %-12s %s%n",
        "",
        "candidates, * = primary, ? = fallback",
        "anyRates",
        "main",
        "backup",
        "@Qualifier",
        "List");
    System.out.printf(
        "%-5s %-42s %-10s %-10s %-10s %-12s %s%n",
        "", "", "(param)", "(param)", "(param)", "(\"backup\")", "");
    row("--", "main", "backup");
    row("P6/7", "main", "backup?");
    row("P6/7", "main", "other", "backup?");
    row("P6", "backup?");
    row("P6", "main?", "backup?");
    row("P6", "main*", "backup");
    row("P6", "main*", "other", "backup?");
    row("P6/7", "main*", "backup*");
    row("--", "main", "other*", "backup?");
    row("--", "main", "backup*?");

    System.out.println("\nthe same with annotations on @Bean methods");
    context("P6", "@Bean main, @Bean @Fallback backup", AnnotatedFallback.class);
    context("P6", "@Bean @Primary main, @Bean backup", AnnotatedPrimary.class);

    System.out.println(
        "\n"
            + "@ConditionalOnMissingBean on beans of the application, only the order of @Import"
            + " differs");
    context("P8", "condition first, real bean second", ConditionFirst.class);
    context("P8", "real bean first, condition second", ConditionLast.class);
    System.out.println("the same condition in an auto-configuration");
    context("P8", "auto-configuration listed first", AutoConfigured.class, Real.class);
    context("P8", "auto-configuration listed last", Real.class, AutoConfigured.class);
    System.out.println("@Fallback instead of the condition");
    context("P8", "fallback first, real bean second", FallbackFirst.class);
    context("P8", "real bean first, fallback second", FallbackLast.class);
    System.out.println("both together");
    context(
        "P8",
        "@Fallback bean of the application + auto-configuration",
        DefaultAsFallback.class,
        AutoConfigured.class);

    System.out.println("\nparameter name against @Priority, changed in 6.2");
    try (var c =
        new AnnotationConfigApplicationContext(
            Urgent.class, Plain.class, Asks.class, AsksPlain.class)) {
      Kit.line("--", "parameter 'anyone', @Priority 1 and 2", c.getBean(Asks.class).anyone());
      Kit.line(
          "--",
          "parameter 'plain' is the name of the bean with 2",
          c.getBean(AsksPlain.class).plain());
    }
  }

  static void row(String id, String... candidates) {
    System.out.printf(
        "%-5s %-42s %-10s %-10s %-10s %-12s %s%n",
        id,
        String.join(" + ", candidates),
        inject(Neutral.class, candidates),
        inject(NamedMain.class, candidates),
        inject(NamedBackup.class, candidates),
        inject(Qualified.class, candidates),
        inject(All.class, candidates));
  }

  static String inject(Class<? extends Record> point, String... candidates) {
    return start(
        c ->
            c.register((registry, env) -> {
              for (var candidate : candidates) register(registry, candidate);
              registry.registerBean("point", point);
            }),
        point);
  }

  static void register(BeanRegistry registry, String candidate) {
    var name = candidate.replaceAll("[*?]", "");
    registry.registerBean(
        name,
        Rates.class,
        spec -> {
          spec.supplier(ctx -> new Rates(name));
          if (candidate.contains("*")) spec.primary();
          if (candidate.contains("?")) spec.fallback();
        });
  }

  static String start(
      Consumer<AnnotationConfigApplicationContext> setup, Class<? extends Record> point) {
    try (var c = new AnnotationConfigApplicationContext()) {
      setup.accept(c);
      c.refresh();
      var injected = point.getRecordComponents()[0].getAccessor();
      injected.setAccessible(true);
      var value = injected.invoke(c.getBean(point));
      return value instanceof List<?> l
          ? l.stream().map(r -> ((Rates) r).name()).toList().toString()
          : ((Rates) value).name();
    } catch (Exception e) {
      Throwable root = e;
      while (root.getCause() != null) root = root.getCause();
      return root instanceof NoUniqueBeanDefinitionException
          ? "FAILS"
          : root.getClass().getSimpleName();
    }
  }

  static void context(String id, String what, Class<?>... configurations) {
    CREATED.clear();
    var injected =
        start(
            c -> {
              c.register(configurations);
              c.registerBean("point", Neutral.class);
            },
            Neutral.class);
    var created = new ArrayList<>(CREATED);
    try (var c = new AnnotationConfigApplicationContext(configurations)) {
      Kit.line(
          id,
          what,
          "beans "
              + new TreeMap<>(c.getBeansOfType(Rates.class)).keySet()
              + ", injected: "
              + injected
              + ", created: "
              + created);
    }
  }

  // --- configurations

  @Configuration(proxyBeanMethods = false)
  static class AnnotatedFallback {
    @Bean
    Rates main() {
      return new Rates("main");
    }

    @Bean
    @Fallback
    Rates backup() {
      return new Rates("backup");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class AnnotatedPrimary {
    @Bean
    @Primary
    Rates main() {
      return new Rates("main");
    }

    @Bean
    Rates backup() {
      return new Rates("backup");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Real {
    @Bean
    Rates real() {
      return new Rates("real");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class DefaultOnCondition {
    @Bean
    @ConditionalOnMissingBean
    Rates defaultRates() {
      return new Rates("default");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class DefaultAsFallback {
    @Bean
    @Fallback
    Rates defaultRates() {
      return new Rates("default");
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import({DefaultOnCondition.class, Real.class})
  static class ConditionFirst {}

  @Configuration(proxyBeanMethods = false)
  @Import({Real.class, DefaultOnCondition.class})
  static class ConditionLast {}

  @Configuration(proxyBeanMethods = false)
  @Import({DefaultAsFallback.class, Real.class})
  static class FallbackFirst {}

  @Configuration(proxyBeanMethods = false)
  @Import({Real.class, DefaultAsFallback.class})
  static class FallbackLast {}

  @AutoConfiguration
  static class RatesAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    Rates autoRates() {
      return new Rates("auto");
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration(RatesAutoConfiguration.class)
  static class AutoConfigured {}

  interface Ranked {}

  @Component("urgent")
  @Priority(1)
  record Urgent() implements Ranked {}

  @Component("plain")
  @Priority(2)
  record Plain() implements Ranked {}

  record Asks(Ranked anyone) {}

  record AsksPlain(Ranked plain) {}
}
