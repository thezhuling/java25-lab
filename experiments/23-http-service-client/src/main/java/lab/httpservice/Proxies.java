package lab.httpservice;

import static lab.httpservice.HttpServiceLab.attempt;
import static lab.httpservice.HttpServiceLab.line;
import static lab.httpservice.HttpServiceLab.starts;
import static lab.httpservice.HttpServiceLab.with;

import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import lab.httpservice.Clients.*;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;
import org.springframework.web.service.registry.HttpServiceProxyRegistry;
import org.springframework.web.service.registry.ImportHttpServices;

/** P4 to P9: what an interface method does, and what stands behind it. */
class Proxies {
  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(
      group = "peer",
      types = {
        Probe.class,
        Results.class,
        Arguments.class,
        Forgotten.class,
        AlphaSearch.class,
        BetaSearch.class
      })
  static class Valid {}

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "peer", types = TwoAnnotations.class)
  static class Invalid {}

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(group = "one", types = Probe.class)
  @ImportHttpServices(group = "two", types = Probe.class)
  static class SameInterfaceTwice {}

  record ByType(Probe probe) {}

  record ByName(Probe one, Probe two) {}

  @Configuration
  @Import(SameInterfaceTwice.class)
  static class InjectedByType {
    @Bean
    ByType byType(Probe probe) {
      return new ByType(probe);
    }
  }

  @Configuration
  @Import(SameInterfaceTwice.class)
  static class InjectedByName {
    @Bean
    ByName byName(
        @Qualifier("one#lab.httpservice.Clients$Probe") Probe one,
        @Qualifier("two#lab.httpservice.Clients$Probe") Probe two) {
      return new ByName(one, two);
    }
  }

  @Configuration
  @EnableAutoConfiguration
  @ImportHttpServices(
      group = "peer",
      types = {Alpha.class, Beta.class, Gamma.class})
  static class OneGroupForAll {}

  /** Prints who called whom, from the interface method to the request. */
  @Configuration
  @Import(Groups.Suppliers.class)
  static class Traced {
    @Bean
    RestClientCustomizer trace() {
      return b ->
          b.requestInterceptor((request, body, next) -> {
            var frames =
                StackWalker.getInstance()
                    .walk(s ->
                        s.filter(f ->
                                f.getClassName()
                                    .matches(
                                        "(jdk\\.proxy|org\\.springframework\\.(aop|web\\.service|web\\.client)).*"))
                            .filter(f ->
                                !f.getClassName().contains("Trace")
                                    && !f.getMethodName().contains("$"))
                            .toList());
            for (var f : frames.reversed())
              System.out.println(
                  "        "
                      + f.getClassName().replace("org.springframework.", "")
                      + "."
                      + f.getMethodName()
                      + ":"
                      + f.getLineNumber());
            return next.execute(request, body);
          });
    }
  }

  static void run(Peer peer) {
    var base = Groups.GROUP + "peer.base-url=" + peer.url;
    with(
        peer,
        Valid.class,
        c -> {
          var results = c.getBean(Results.class);
          line("P4", "404", attempt(() -> results.body(404)));
          line("P4", "429", attempt(() -> results.body(429)));
          line("P4", "503", attempt(() -> results.body(503)));
          line("P4", "404, returns ResponseEntity<T>", attempt(() -> results.entity(404)));
          line("P4", "404, returns Optional<T>", attempt(() -> results.optional(404)));
          line(
              "P4",
              "201, returns ResponseEntity<T>",
              attempt(() -> {
                var r = results.entity(201);
                return r.getStatusCode()
                    + ", X-Request-Id "
                    + r.getHeaders().getFirst("X-Request-Id")
                    + ", "
                    + r.getBody();
              }));
          line(
              "P4",
              "200, returns HttpHeaders",
              attempt(() -> "X-Request-Id " + results.headers(200).getFirst("X-Request-Id")));
          line(
              "P4",
              "204, returns T and Optional<T>",
              attempt(() -> results.body(204)) + ", " + attempt(() -> results.optional(204)));

          System.out.println();
          var arguments = c.getBean(Arguments.class);
          sent(peer, "P5", "@RequestParam null", () -> arguments.plain(null));
          sent(peer, "P5", "@PathVariable null", () -> arguments.path(null));
          sent(peer, "P5", "@RequestBody null", () -> arguments.body(null));
          sent(
              peer,
              "P5",
              "@RequestParam(required = false) null",
              () -> arguments.notRequired(null));
          sent(peer, "P5", "@RequestParam @Nullable null", () -> arguments.nullable(null));
          sent(peer, "P5", "@RequestParam empty string", () -> arguments.plain(""));
          var byHand = c.getBean(RestClient.Builder.class).build();
          sent(
              peer,
              "-",
              "    for comparison, uri(\"/q?from={from}\", null) by hand",
              () ->
                  byHand
                      .get()
                      .uri(peer.url + "/q?from={from}", (Object) null)
                      .retrieve()
                      .body(String.class));
          sent(
              peer,
              "P5",
              "@RequestParam with special characters",
              () -> arguments.plain("a b+c&d"));

          System.out.println();
          var forgotten = c.getBean(Forgotten.class);
          line(
              "P6",
              "@GetExchange and @PostExchange on one method",
              starts(peer, Invalid.class, base));
          sent(
              peer,
              "P6",
              "starts; a parameter without annotation",
              () -> forgotten.parameter("HKG"));
          sent(peer, "P6", "starts; a method without annotation", forgotten::method);

          System.out.println();
          sent(peer, "P7", "Search<AlphaBody>", () -> c.getBean(AlphaSearch.class).search("HKG"));
          sent(peer, "P7", "Search<BetaBody>", () -> c.getBean(BetaSearch.class).search("HKG"));
        },
        base);

    String[] two = {
      Groups.GROUP + "one.base-url=" + peer.url + "/one",
      Groups.GROUP + "two.base-url=" + peer.url + "/two"
    };
    line(
        "P7",
        "one interface in two groups, injected by type",
        starts(peer, InjectedByType.class, two));
    with(
        peer,
        InjectedByName.class,
        c -> {
          line("P7", "    bean names", List.of(c.getBeanNamesForType(Probe.class)));
          line(
              "P7",
              "    @Qualifier with the bean name",
              attempt(() ->
                  c.getBean(ByName.class).one.where()
                      + "   "
                      + c.getBean(ByName.class).two.where()));
          var registry = c.getBean(HttpServiceProxyRegistry.class);
          line(
              "P7",
              "    registry.getClient(group, type)",
              attempt(() ->
                  registry.getClient("one", Probe.class).where()
                      + "   "
                      + registry.getClient("two", Probe.class).where()));
          line(
              "P7", "    registry.getClient(type)", attempt(() -> registry.getClient(Probe.class)));
        },
        two);

    System.out.println();
    with(
        peer,
        Valid.class,
        c -> {
          var probe = c.getBean(Probe.class);
          line(
              "P8",
              "class, JDK proxy",
              probe.getClass().getName()
                  + ", "
                  + Proxy.isProxyClass(probe.getClass())
                  + ", code source "
                  + probe.getClass().getProtectionDomain().getCodeSource());
          line(
              "P8",
              "interfaces",
              Arrays.stream(probe.getClass().getInterfaces())
                  .map(Class::getSimpleName)
                  .collect(Collectors.joining(", ")));
          line(
              "P8",
              "what runs for every call",
              Arrays.stream(((Advised) probe).getAdvisors())
                  .map(a -> a.getAdvice().getClass().getName().replaceAll(".*\\.", ""))
                  .toList());
          line("P8", "a default method", attempt(probe::twice));
          line("P8", "toString()", attempt(probe::toString));
          line(
              "P8",
              "equals(itself), hashCode()",
              attempt(() -> probe.equals(probe) + ", " + (probe.hashCode() == probe.hashCode())));
        },
        base);
    String[] three = {
      Groups.GROUP + "alpha.base-url=" + peer.url,
      Groups.GROUP + "beta.base-url=" + peer.url,
      Groups.GROUP + "gamma.base-url=" + peer.url
    };
    with(
        peer,
        Traced.class,
        c -> {
          line("P8", "from alpha.search(...) to the interceptor, spring-web 7.1.1:", "");
          c.getBean(Alpha.class).search("HKG", "TPE", "2027-03-01");
        },
        three);

    System.out.println();
    connections(peer, "three groups, one address", Groups.Suppliers.class, three);
    connections(peer, "one group with the three interfaces", OneGroupForAll.class, base);
  }

  static void sent(Peer peer, String id, String what, Callable<?> call) {
    int before = peer.requests.size();
    var seen = attempt(call);
    line(
        id,
        what,
        (peer.requests.size() == before ? "nothing sent" : peer.requests.getLast())
            + "   "
            + (seen.startsWith("/") ? "" : seen));
  }

  static void connections(Peer peer, String what, Class<?> config, String... properties) {
    with(
        peer,
        config,
        c -> {
          peer.connections.clear();
          for (int i = 0; i < 2; i++) {
            c.getBean(Alpha.class).search("HKG", "TPE", "2027-03-01");
            c.getBean(Beta.class).search("HKG", "TPE", "2027-03-01");
            c.getBean(Gamma.class).bytes(Groups.ENVELOPE.getBytes(Peer.GB18030));
          }
          line(
              "P9", what + ", 6 calls one after another", peer.connections.size() + " connections");
          var tags =
              c.getBean(MeterRegistry.class).find("http.client.requests").timers().stream()
                  .map(t -> t.getId().getTag("uri") + " " + t.getId().getTag("client.name"))
                  .sorted()
                  .toList();
          line("P9", "    tags uri and client.name of http.client.requests", tags);
        },
        properties);
  }
}
