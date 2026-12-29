package lab.httpservice;

import static lab.httpservice.HttpServiceLab.arguments;
import static lab.httpservice.HttpServiceLab.attempt;
import static lab.httpservice.HttpServiceLab.builder;
import static lab.httpservice.HttpServiceLab.line;
import static lab.httpservice.HttpServiceLab.logged;
import static lab.httpservice.HttpServiceLab.with;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import lab.httpservice.Clients.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/** P1 to P3: declare, configure, and who has the last word. */
class Groups {
  static final String GROUP = "spring.http.serviceclient.", ALL = "spring.http.clients.";
  static final String ENVELOPE = "<Envelope xmlns=\"urn:gamma\"><agency>演示旅行社</agency></Envelope>";

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "alpha", types = Alpha.class)
  @ImportHttpServices(group = "beta", types = Beta.class)
  @ImportHttpServices(group = "gamma", types = Gamma.class)
  static class Suppliers {}

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "probe", types = Probe.class)
  static class OneGroup {}

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "fixed", types = Fixed.class)
  static class FixedAddress {}

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "alphaSupplier", types = Probe.class)
  static class CamelCase {}

  @Configuration
  @Import(OneGroup.class)
  static class Customizer {
    @Bean
    RestClientCustomizer everyClient(org.springframework.core.env.Environment env) {
      return b ->
          b.baseUrl(env.getProperty("peer.url") + "/customizer")
              .defaultHeaders(h -> h.set("X-From", "customizer"));
    }
  }

  @Configuration
  @Import(Customizer.class)
  static class CustomizerAndConfigurer {
    @Bean
    RestClientHttpServiceGroupConfigurer mine(org.springframework.core.env.Environment env) {
      return groups ->
          groups
              .filterByName("probe")
              .forEachClient((group, b) ->
                  b.baseUrl(env.getProperty("peer.url") + "/configurer")
                      .defaultHeaders(h -> h.set("X-From", "configurer")));
    }
  }

  @Configuration
  @Import(OneGroup.class)
  static class WrongNameInCode {
    @Bean
    RestClientHttpServiceGroupConfigurer mine(org.springframework.core.env.Environment env) {
      return groups ->
          groups
              .filterByName("prob")
              .forEachClient((group, b) -> b.baseUrl(env.getProperty("peer.url") + "/configurer"));
    }
  }

  /** A new request factory knows nothing of the properties. */
  @Configuration
  @Import(OneGroup.class)
  static class NewFactory {
    @Bean
    RestClientHttpServiceGroupConfigurer mine() {
      return groups ->
          groups.forEachClient(
              (group, b) -> b.requestFactory(ClientHttpRequestFactoryBuilder.jdk().build()));
    }
  }

  /**
   * Starting from the injected settings keeps spring.http.clients.*, but not the values of the
   * group.
   */
  @Configuration
  @Import(OneGroup.class)
  static class FactoryFromInjectedSettings {
    @Bean
    RestClientHttpServiceGroupConfigurer mine(
        ClientHttpRequestFactoryBuilder<?> factories, HttpClientSettings settings) {
      return groups ->
          groups.forEachClient((group, b) -> b.requestFactory(factories.build(settings)));
    }
  }

  /** Runs before the one of Boot, which then sets its own factory. */
  @Configuration
  @Import(OneGroup.class)
  static class TooEarly {
    @Bean
    RestClientHttpServiceGroupConfigurer mine(ClientHttpRequestFactoryBuilder<?> factories) {
      return new RestClientHttpServiceGroupConfigurer() {
        @Override
        public void configureGroups(Groups<RestClient.Builder> groups) {
          groups.forEachClient((group, b) ->
              b.requestFactory(
                  factories.build(
                      HttpClientSettings.defaults().withReadTimeout(Duration.ofMillis(200)))));
        }

        @Override
        public int getOrder() {
          return Ordered.HIGHEST_PRECEDENCE;
        }
      };
    }
  }

  static void run(Peer peer) {
    var base = "base-url=" + peer.url;
    with(
        peer,
        Suppliers.class,
        c -> {
          line(
              "P1",
              "alpha, JSON",
              attempt(() -> c.getBean(Alpha.class).search("HKG", "TPE", "2027-03-01")));
          line(
              "P1",
              "beta, JSON with other names",
              attempt(() -> c.getBean(Beta.class).search("HKG", "TPE", "2027-03-01")));
          line("P1", "    the request", peer.requests.getLast());
          var gamma = c.getBean(Gamma.class);
          line(
              "P1",
              "gamma, byte[] in GB18030",
              attempt(
                  () -> new String(gamma.bytes(ENVELOPE.getBytes(Peer.GB18030)), Peer.GB18030)));
          line(
              "P1",
              "gamma, String, contentType has the charset",
              attempt(() -> gamma.text(ENVELOPE)));
          line(
              "P1",
              "gamma, answer as a JAXB object",
              attempt(
                  () -> gamma.object(ENVELOPE.getBytes(Peer.GB18030)).fares.getFirst().carrier));
        },
        GROUP + "alpha." + base,
        GROUP + "beta." + base,
        GROUP + "gamma." + base);

    System.out.println();
    timeout(peer, "all 200 ms", OneGroup.class, ALL + "read-timeout=200ms");
    timeout(
        peer,
        "all 200 ms, group 5 s",
        OneGroup.class,
        ALL + "read-timeout=200ms",
        GROUP + "probe.read-timeout=5s");
    timeout(
        peer,
        "all 5 s, group 200 ms",
        OneGroup.class,
        ALL + "read-timeout=5s",
        GROUP + "probe.read-timeout=200ms");
    timeout(
        peer,
        "all 200 ms, the group has only a connect timeout",
        OneGroup.class,
        ALL + "read-timeout=200ms",
        GROUP + "probe.connect-timeout=1s");
    timeout(
        peer,
        "group 200 ms, configurer sets a new factory",
        NewFactory.class,
        GROUP + "probe.read-timeout=200ms");
    timeout(
        peer,
        "group 200 ms, its factory built from the injected settings",
        FactoryFromInjectedSettings.class,
        GROUP + "probe.read-timeout=200ms");
    timeout(
        peer,
        "all 200 ms, its factory built from the injected settings",
        FactoryFromInjectedSettings.class,
        ALL + "read-timeout=200ms");
    timeout(peer, "nothing, configurer with 200 ms but ordered before Boot's", TooEarly.class);

    System.out.println();
    String[] group = {
      GROUP + "probe." + base + "/group", GROUP + "probe.default-header.X-From=group"
    };
    with(
        peer,
        OneGroup.class,
        c -> {
          line("P2", "group properties", c.getBean(Probe.class).where());
          line(
              "P2", "    and a header in the annotation", c.getBean(Probe.class).whereWithHeader());
        },
        group);
    with(
        peer,
        Customizer.class,
        c -> line("P2", "    and a RestClientCustomizer bean", c.getBean(Probe.class).where()),
        group);
    with(
        peer,
        CustomizerAndConfigurer.class,
        c -> line("P2", "    and a group configurer bean", c.getBean(Probe.class).where()),
        group);

    System.out.println();
    startsAndCalls(peer, "no base-url", OneGroup.class);
    startsAndCalls(
        peer, "group name wrong in the properties: prob", OneGroup.class, GROUP + "prob." + base);
    startsAndCalls(peer, "group name wrong in filterByName", WrongNameInCode.class);
    with(
        peer,
        FixedAddress.class,
        c ->
            line(
                "P3",
                "address in the annotation, fixed.read-timeout=200ms",
                slow(() -> c.getBean(Fixed.class).slow())),
        GROUP + "fixed.read-timeout=200ms");
    with(
        peer,
        FixedAddress.class,
        c ->
            line(
                "P3",
                "    group name wrong: fixd.read-timeout=200ms",
                slow(() -> c.getBean(Fixed.class).slow())),
        GROUP + "fixd.read-timeout=200ms");
    line("-", "group alphaSupplier, address only in an environment variable", env(peer, false));
    line("-", "    the same, and the group has any other key in a file", env(peer, true));
  }

  static void timeout(Peer peer, String what, Class<?> config, String... properties) {
    var all = new java.util.ArrayList<>(java.util.List.of(properties));
    all.add(GROUP + "probe.base-url=" + peer.url);
    with(
        peer,
        config,
        c -> line("P2", what, slow(() -> c.getBean(Probe.class).slow())),
        all.toArray(String[]::new));
  }

  /** The answer takes 800 ms: a limit of 200 ms cuts it, a limit of 5 s or none does not. */
  static String slow(Callable<?> call) {
    var seen = attempt(call);
    return seen.equals("ok")
        ? "waited for the answer"
        : seen.contains("Timeout") ? "timed out" : seen;
  }

  static void startsAndCalls(Peer peer, String what, Class<?> config, String... properties) {
    int before = peer.requests.size();
    var context = new org.springframework.context.ConfigurableApplicationContext[1];
    int logged = logged(() -> context[0] = HttpServiceLab.start(peer, config, properties));
    try (var c = context[0]) {
      line("P3", what, "starts, " + logged + " lines logged at WARN or above");
      line("P3", "    the call", attempt(() -> c.getBean(Probe.class).where()));
      boolean caught;
      try {
        c.getBean(Probe.class).where();
        caught = false;
      } catch (RestClientException e) {
        caught = true;
      } catch (RuntimeException e) {
        caught = false;
      }
      line(
          "P3",
          "    caught by catch (RestClientException), requests sent",
          caught + ", " + (peer.requests.size() - before));
    }
  }

  /**
   * A map key keeps its spelling, and an environment variable has no lower case letters to keep.
   */
  static String env(Peer peer, boolean alsoInFile) {
    Map<String, Object> variables =
        new HashMap<>(Map.of("SPRING_HTTP_SERVICECLIENT_ALPHASUPPLIER_BASEURL", peer.url));
    var environment =
        new StandardEnvironment() {
          @Override
          public Map<String, Object> getSystemEnvironment() {
            return variables;
          }
        };
    var properties =
        alsoInFile ? new String[] {GROUP + "alphaSupplier.connect-timeout=1s"} : new String[0];
    try (var c =
        builder(peer, CamelCase.class).environment(environment).run(arguments(properties))) {
      return attempt(() -> c.getBean(Probe.class).where());
    }
  }
}
