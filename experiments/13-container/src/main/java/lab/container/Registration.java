package lab.container;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import lab.container.ways.BeanMethodsWay;
import lab.container.ways.BeanRegistrarWay;
import lab.container.ways.ImportBeanDefinitionRegistrarWay;
import lab.container.ways.RegistryPostProcessorWay;
import lab.container.ways.Settings;
import lab.container.ways.SupplierClient;
import lab.container.ways.Transport;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.GeneratedFiles.Kind;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.aot.generate.NameGenerator;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.env.Environment;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.javapoet.ClassName;
import org.springframework.stereotype.Component;

/** Section 1: four ways to register one client per configured supplier. */
class Registration {
  static final Map<String, Class<?>> WAYS = new LinkedHashMap<>();

  static {
    WAYS.put("@Bean methods", BeanMethodsWay.class);
    WAYS.put("ImportBeanDefinitionRegistrar", ImportBeanDefinitionRegistrarWay.class);
    WAYS.put("RegistryPostProcessor", RegistryPostProcessorWay.class);
    WAYS.put("BeanRegistrar", BeanRegistrarWay.class);
  }

  static void run() throws IOException {
    Kit.section("1 (required) one client per configured supplier, registered in four ways");
    WAYS.forEach((name, way) -> {
      Kit.with(
          "P1",
          name + ", 3 configured",
          List.of(way, Shared.class),
          c ->
              Kit.line(
                  "P1", name + ", 3 configured", clients(c).size() + " " + clients(c).values()),
          suppliers(3));
      Kit.with(
          "P1",
          name + ", 5 configured",
          List.of(way, Shared.class),
          c ->
              Kit.line(
                  "P1", name + ", 5 configured", clients(c).size() + " " + clients(c).keySet()),
          suppliers(5));
    });
    for (var way : WAYS.entrySet())
      Kit.line("P1", way.getKey() + ", lines of code", linesOfCode(way.getValue()));

    System.out.println();
    var builder =
        "Object f() { return"
            + " org.springframework.beans.factory.support.BeanDefinitionBuilder.genericBeanDefinition(";
    compile(
        "P1",
        "BeanDefinitionBuilder, Transport::new",
        builder + "Transport.class, Transport::new); }");
    compile(
        "P1",
        "BeanRegistrar, supplier(Transport::new)",
        "void f(org.springframework.beans.factory.BeanRegistry r) { r.registerBean(\"t\","
            + " Transport.class, s -> s.supplier(Transport::new)); }");
    compile(
        "P1",
        "BeanRegistrar, supplier(ctx -> new Transport())",
        "void f(org.springframework.beans.factory.BeanRegistry r) { r.registerBean(\"t\","
            + " Transport.class, s -> s.supplier(ctx -> new Transport())); }");
    Kit.with(
        "P1",
        "BeanRegistrar without a supplier",
        List.of(ByConstructor.class, Shared.class),
        c ->
            Kit.line(
                "P1",
                "BeanRegistrar without a supplier, constructor injection",
                c.getBean(NeedsTransport.class)));
    compile(
        "P2",
        "BeanRegistrar, supplier of the wrong type",
        """
        void f(org.springframework.beans.factory.BeanRegistry r) {
            r.registerBean("alpha", SupplierClient.class, spec -> spec.supplier(ctx -> "not a client"));
        }\
        """);
    compile(
        "P2",
        "BeanDefinitionBuilder, supplier of the wrong type",
        """
        Object f() { return org.springframework.beans.factory.support.BeanDefinitionBuilder.genericBeanDefinition(SupplierClient.class, () -> "not a client"); }\
        """);
    compile(
        "P2",
        "setInstanceSupplier, supplier of the wrong type",
        """
        void f(org.springframework.beans.factory.support.RootBeanDefinition d) { d.setInstanceSupplier(() -> "not a client"); }\
        """);
    compile(
        "P2",
        "BeanRegistrar, one constructor argument missing",
        """
        void f(org.springframework.beans.factory.BeanRegistry r) {
            r.registerBean("alpha", SupplierClient.class, spec -> spec.supplier(ctx -> new SupplierClient("alpha", "http://alpha", null)));
        }\
        """);
    compile(
        "P2",
        "addConstructorArgValue, one argument missing",
        """
        Object f() { return org.springframework.beans.factory.support.BeanDefinitionBuilder.genericBeanDefinition(SupplierClient.class).addConstructorArgValue("alpha").addConstructorArgValue("http://alpha"); }\
        """);
    for (var broken : List.<Class<?>>of(WrongSupplier.class, MissingArgument.class)) {
      for (var user : List.<Class<?>>of(Shared.class, NeedsClient.class)) {
        var what =
            "started: "
                + broken.getSimpleName()
                + (user == NeedsClient.class ? ", client injected" : ", nobody asks for it");
        Kit.with(
            "P2",
            what,
            List.of(broken, Shared.class, user),
            c ->
                Kit.line(
                    "P2",
                    what,
                    "starts, alpha is a " + c.getBean("alpha").getClass().getSimpleName()));
      }
    }

    System.out.println();
    WAYS.forEach((name, way) -> {
      Kit.with(
          "P3",
          name + ", timeout=abc",
          List.of(way, Shared.class),
          c -> Kit.line("P3", name + ", timeout=abc", "starts"),
          Arrays.stream(suppliers(3)).map(a -> a.replace("200ms", "abc")).toArray(String[]::new));
    });
    WAYS.forEach((name, way) ->
        Kit.with(
            "P3",
            name + ", name taken",
            List.of(TakenName.class, way, Shared.class),
            c -> Kit.line("P3", name + ", name taken", "starts, " + clients(c)),
            suppliers(3)));
    WAYS.forEach((name, way) ->
        Kit.with(
            "--",
            name + ", no Transport bean",
            List.of(way),
            c -> Kit.line("--", name + ", no Transport bean", "starts"),
            suppliers(3)));

    System.out.println();
    WAYS.forEach((name, way) ->
        Kit.with(
            "P4",
            name + " + default in an auto-configuration",
            List.of(way, Shared.class, WithDefaultClient.class),
            c -> Kit.line("P4", name + " + auto-configured default", clients(c).keySet()),
            suppliers(3)));

    System.out.println();
    Kit.with(
        "P5",
        "@Component only",
        List.of(ComponentOnly.class, Shared.class),
        c ->
            Kit.line(
                "P5",
                "BeanRegistrar as @Component, no @Import",
                clients(c).size()
                    + " clients, bean of the registrar itself: "
                    + (c.getBeanNamesForType(BeanRegistrar.class).length == 1)
                    + ", warnings: "
                    + warnings()));
    Kit.with(
        "P5",
        "BeanRegistrar(Environment)",
        List.of(ConstructorArgument.class),
        c -> Kit.line("P5", "BeanRegistrar(Environment)", "starts"));
    Kit.with(
        "P5",
        "containsBean",
        List.of(RegistrarFirst.class),
        c -> Kit.line("P5", "containsBean, other configuration comes later", clients(c).keySet()));
    Kit.with(
        "P5",
        "containsBean",
        List.of(RegistrarLast.class),
        c -> Kit.line("P5", "containsBean, other configuration came earlier", clients(c).keySet()));
    WAYS.forEach((name, way) -> {
      SupplierClient.SHUTDOWNS.set(0);
      Kit.with("P5", name, List.of(way, Shared.class), c -> {}, suppliers(3));
      Kit.line(
          "P5", name + ", shutdown() calls on close", SupplierClient.SHUTDOWNS.get() + " of 3");
    });
    Kit.with("P5", "AutoCloseable", List.of(CloseableClients.class), c -> {});
    Kit.line("P5", "BeanRegistrar with an AutoCloseable bean, closed", CloseableClient.closed);

    System.out.println();
    WAYS.forEach(Registration::aot);
    aot("ImportBeanDefinitionRegistrar, arguments, Duration", ArgumentValues.class);
    aot("ImportBeanDefinitionRegistrar, arguments, String", TextArgumentValues.class);
  }

  /** Only generates the sources of an AOT build, does not compile or run them. */
  static void aot(String name, Class<?> way) {
    var context = new AnnotationConfigApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(new SimpleCommandLinePropertySource(suppliers(3)));
    context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
    context.register(way, Shared.class);
    var files = new InMemoryGeneratedFiles();
    try {
      var generation = new DefaultGenerationContext(new NameGenerator(ClassName.get(way)), files);
      new ApplicationContextAotGenerator().processAheadOfTime(context, generation);
      generation.writeGeneratedContent();
      var code = new StringBuilder();
      for (var path : files.getGeneratedFiles(Kind.SOURCE).keySet())
        code.append(files.getGeneratedFileContent(Kind.SOURCE, path));
      Kit.line(
          "--",
          "AOT: " + name,
          "generated, supplier names in the code: "
              + code.toString().contains("alpha")
              + ", calls the registrar at run time: "
              + code.toString().contains(".register(new BeanRegistryAdapter("));
    } catch (Exception e) {
      Kit.line("--", "AOT: " + name, "FAILS");
      Kit.explain(e);
    }
  }

  static Map<String, SupplierClient> clients(ApplicationContext c) {
    return new TreeMap<>(c.getBeansOfType(SupplierClient.class));
  }

  static String[] suppliers(int n) {
    return List.of("alpha", "beta", "gamma", "delta", "epsilon").subList(0, n).stream()
        .flatMap(s ->
            List.of(
                "--suppliers." + s + ".url=http://" + s,
                "--suppliers." + s + ".timeout=" + (s.equals("beta") ? 200 : 100) + "ms")
                .stream())
        .toArray(String[]::new);
  }

  static long warnings() {
    return Kit.LOG.list.stream()
        .filter(e -> e.getLevel().isGreaterOrEqual(ch.qos.logback.classic.Level.WARN))
        .count();
  }

  /** Without package, imports, comments and blank lines. */
  static String linesOfCode(Class<?> way) throws IOException {
    try (var in = way.getResourceAsStream(way.getSimpleName() + ".java")) {
      var code =
          new String(in.readAllBytes())
              .lines()
              .map(String::strip)
              .filter(l ->
                  !l.isEmpty()
                      && !l.startsWith("package")
                      && !l.startsWith("import ")
                      && !l.startsWith("/")
                      && !l.startsWith("*"))
              .toList();
      return code.size()
          + " lines, "
          + code.stream().mapToInt(String::length).sum()
          + " characters";
    }
  }

  static void compile(String id, String what, String method) {
    var source =
        new SimpleJavaFileObject(URI.create("string:///Probe.java"), JavaFileObject.Kind.SOURCE) {
          @Override
          public CharSequence getCharContent(boolean ignore) {
            return "import lab.container.ways.SupplierClient;\n"
                + "import lab.container.ways.Transport;\n"
                + "class Probe {\n"
                + method
                + "\n}";
          }
        };
    var problems = new DiagnosticCollector<JavaFileObject>();
    var compiler = ToolProvider.getSystemJavaCompiler();
    // should-stop=FLOW: check everything, write no class file
    var ok =
        compiler
            .getTask(
                null,
                null,
                problems,
                List.of(
                    "-proc:none",
                    "-implicit:none",
                    "-Xlint:none",
                    "-XDshould-stop.ifNoError=FLOW",
                    "-classpath",
                    System.getProperty("java.class.path")),
                null,
                List.of(source))
            .call();
    Kit.line(id, "javac: " + what, ok ? "compiles" : "DOES NOT COMPILE");
    problems.getDiagnostics().stream()
        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
        .flatMap(d -> d.getMessage(java.util.Locale.ENGLISH).lines())
        .filter(l -> !l.isBlank())
        .limit(3)
        .forEach(l -> System.out.println("       | " + l.strip()));
  }

  // --- small configurations

  @Configuration(proxyBeanMethods = false)
  static class Shared {
    @Bean
    Transport transport() {
      return new Transport();
    }
  }

  record NeedsTransport(Transport transport) {}

  @Configuration(proxyBeanMethods = false)
  @Import(ByConstructor.Registrar.class)
  static class ByConstructor {
    static class Registrar implements BeanRegistrar {
      @Override
      public void register(BeanRegistry registry, Environment env) {
        registry.registerBean("byConstructor", NeedsTransport.class);
      }
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class TakenName {
    @Bean
    SupplierClient alpha() {
      return client("taken");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class NeedsClient {
    @Bean
    String user(SupplierClient client) {
      return "uses " + client;
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(WrongSupplier.Registrar.class)
  static class WrongSupplier {
    static class Registrar implements ImportBeanDefinitionRegistrar {
      @Override
      public void registerBeanDefinitions(AnnotationMetadata m, BeanDefinitionRegistry registry) {
        var d = new RootBeanDefinition(SupplierClient.class);
        d.setInstanceSupplier(() -> "not a client");
        registry.registerBeanDefinition("alpha", d);
      }
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(MissingArgument.Registrar.class)
  static class MissingArgument {
    static class Registrar implements ImportBeanDefinitionRegistrar {
      @Override
      public void registerBeanDefinitions(AnnotationMetadata m, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition(
            "alpha",
            BeanDefinitionBuilder.genericBeanDefinition(SupplierClient.class)
                .addConstructorArgValue("alpha")
                .addConstructorArgValue("http://alpha")
                .getBeanDefinition());
      }
    }
  }

  /** The old way without a supplier: everything is data in the bean definition. */
  @Configuration(proxyBeanMethods = false)
  @Import(ArgumentValues.Registrar.class)
  static class ArgumentValues {
    static class Registrar implements ImportBeanDefinitionRegistrar {
      private final Environment env;

      Registrar(Environment env) {
        this.env = env;
      }

      @Override
      public void registerBeanDefinitions(AnnotationMetadata m, BeanDefinitionRegistry registry) {
        Settings.all(env)
            .forEach((name, s) ->
                registry.registerBeanDefinition(
                    name,
                    BeanDefinitionBuilder.genericBeanDefinition(SupplierClient.class)
                        .addConstructorArgValue(name)
                        .addConstructorArgValue(s.url())
                        .addConstructorArgValue(s.timeout())
                        .addConstructorArgReference("transport")
                        .getBeanDefinition()));
      }
    }
  }

  /** The same, but the timeout stays text until the bean is created. */
  @Configuration(proxyBeanMethods = false)
  @Import(TextArgumentValues.Registrar.class)
  static class TextArgumentValues {
    static class Registrar implements ImportBeanDefinitionRegistrar {
      private final Environment env;

      Registrar(Environment env) {
        this.env = env;
      }

      @Override
      public void registerBeanDefinitions(AnnotationMetadata m, BeanDefinitionRegistry registry) {
        Settings.all(env)
            .forEach((name, s) ->
                registry.registerBeanDefinition(
                    name,
                    BeanDefinitionBuilder.genericBeanDefinition(SupplierClient.class)
                        .addConstructorArgValue(name)
                        .addConstructorArgValue(s.url())
                        .addConstructorArgValue(s.timeout().toMillis() + "ms")
                        .addConstructorArgReference("transport")
                        .getBeanDefinition()));
      }
    }
  }

  @AutoConfiguration
  static class DefaultClientAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    SupplierClient autoConfiguredDefault() {
      return client("default");
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration(DefaultClientAutoConfiguration.class)
  static class WithDefaultClient {}

  @Component
  static class ComponentOnly implements BeanRegistrar {
    @Override
    public void register(BeanRegistry registry, Environment env) {
      registry.registerBean("alpha", SupplierClient.class, s -> s.supplier(ctx -> client("alpha")));
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(ConstructorArgument.Registrar.class)
  static class ConstructorArgument {
    static class Registrar implements BeanRegistrar {
      Registrar(Environment env) {}

      @Override
      public void register(BeanRegistry registry, Environment env) {}
    }
  }

  /** Registers a default only if no client is there yet. containsBean came with Spring 7.1. */
  static class DefaultIfMissing implements BeanRegistrar {
    @Override
    public void register(BeanRegistry registry, Environment env) {
      if (!registry.containsBean(SupplierClient.class))
        registry.registerBean(
            "registrarDefault", SupplierClient.class, s -> s.supplier(ctx -> client("default")));
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(DefaultIfMissing.class)
  static class RegistrarConfig {}

  @Configuration(proxyBeanMethods = false)
  @Import({RegistrarConfig.class, TakenName.class})
  static class RegistrarFirst {}

  @Configuration(proxyBeanMethods = false)
  @Import({TakenName.class, RegistrarConfig.class})
  static class RegistrarLast {}

  static class CloseableClient implements AutoCloseable {
    static boolean closed;

    @Override
    public void close() {
      closed = true;
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(CloseableClients.Registrar.class)
  static class CloseableClients {
    static class Registrar implements BeanRegistrar {
      @Override
      public void register(BeanRegistry registry, Environment env) {
        registry.registerBean(CloseableClient.class);
      }
    }
  }

  static SupplierClient client(String name) {
    return new SupplierClient(
        name, "http://" + name, java.time.Duration.ofMillis(1), new Transport());
  }
}
