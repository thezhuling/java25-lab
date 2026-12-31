package lab.grpc;

import io.grpc.BindableService;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import lab.alpha.v1.AlphaSupplierGrpc;
import lab.alpha.v1.AlphaSupplierGrpc.AlphaSupplierBlockingStub;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerExecutorProvider;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.ImportGrpcClients;
import org.springframework.grpc.server.exception.GrpcExceptionHandler;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;

/** Small applications: servers on free ports, and clients that are told where to go. */
class Apps {
  record Server(ConfigurableApplicationContext context) implements AutoCloseable {
    AlphaService service() {
      return context.getBean(AlphaService.class);
    }

    int port() {
      return context.getBean(GrpcServerLifecycle.class).getPort();
    }

    @Override
    public void close() {
      context.close();
    }
  }

  record Client(ConfigurableApplicationContext context) implements AutoCloseable {
    AlphaSupplierBlockingStub stub() {
      return context.getBean(AlphaSupplierBlockingStub.class);
    }

    io.grpc.ManagedChannel channel() {
      return context.getBean(GrpcChannelFactory.class).createChannel("alpha");
    }

    @Override
    public void close() {
      context.close();
    }
  }

  static Server server(Class<?> extra, String... properties) {
    var all = new ArrayList<>(List.of(properties));
    all.add("spring.grpc.server.port=0");
    all.add("spring.grpc.server.address=127.0.0.1");
    var sources =
        extra == null ? new Class<?>[] {ServerApp.class} : new Class<?>[] {ServerApp.class, extra};
    return new Server(start(sources, all));
  }

  static Client client(int port, String... properties) {
    var all = new ArrayList<>(List.of(properties));
    all.add("spring.grpc.server.enabled=false");
    all.add("spring.grpc.client.channel.alpha.target=static://127.0.0.1:" + port);
    return new Client(start(new Class<?>[] {ClientApp.class}, all));
  }

  private static ConfigurableApplicationContext start(Class<?>[] sources, List<String> all) {
    return new SpringApplicationBuilder(sources)
        .web(WebApplicationType.NONE)
        .run(all.stream().map(p -> "--" + p).toArray(String[]::new));
  }

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  static class ServerApp {
    @Bean
    AlphaService alphaService() {
      return new AlphaService();
    }

    /**
     * The same methods under the package that the exercise uses, the bytes do not know the name.
     */
    @Bean
    BindableService alphaForTheExercise(AlphaService service) {
      return () -> {
        var original = service.bindService();
        var renamed = ServerServiceDefinition.builder("exercise.alpha.v1.AlphaSupplier");
        original
            .getMethods()
            .forEach(m -> rename(renamed, m, original.getServiceDescriptor().getName()));
        return renamed.build();
      };
    }

    private static <Q, R> void rename(
        ServerServiceDefinition.Builder to,
        io.grpc.ServerMethodDefinition<Q, R> method,
        String original) {
      var descriptor = method.getMethodDescriptor();
      var name =
          descriptor.getFullMethodName().replace(original, "exercise.alpha.v1.AlphaSupplier");
      to.addMethod(
          descriptor.toBuilder().setFullMethodName(name).build(), method.getServerCallHandler());
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  @ImportGrpcClients(target = "alpha", types = AlphaSupplierGrpc.AlphaSupplierBlockingStub.class)
  static class ClientApp {}

  @Configuration(proxyBeanMethods = false)
  static class VirtualThreads {
    @Bean
    GrpcServerExecutorProvider executorProvider() {
      var executor = Executors.newVirtualThreadPerTaskExecutor();
      return () -> executor;
    }
  }

  /** Writes the log that the default does not write, and leaves the status to the default. */
  @Configuration(proxyBeanMethods = false)
  static class LogUnhandled {
    @Bean
    GrpcExceptionHandler logUnhandled() {
      return e -> {
        LoggerFactory.getLogger("lab.unhandled").error("unhandled", e);
        return null;
      };
    }
  }

  /** The same, with a status of its own. */
  @Configuration(proxyBeanMethods = false)
  static class LogAndAnswer {
    @Bean
    GrpcExceptionHandler logAndAnswer() {
      return e -> {
        LoggerFactory.getLogger("lab.unhandled").error("unhandled", e);
        return Status.INTERNAL.withDescription("see the log of the supplier").asException();
      };
    }
  }

  private Apps() {}
}
