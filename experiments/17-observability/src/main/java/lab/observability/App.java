package lab.observability;

import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.annotation.Observed;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

/** The service under observation: one request, three suppliers in parallel, two SQL statements. */
@SpringBootApplication
class App {
  static final Logger log = LoggerFactory.getLogger(App.class);

  /** How the suppliers get their threads. Only the hand-over of the context differs. */
  enum Handover {
    PLAIN,
    SUPPLY_ASYNC,
    MDC_BY_HAND,
    CONTEXT_EXECUTOR,
    TASK_DECORATOR
  }

  @Bean
  RestClient suppliers(RestClient.Builder builder, @Value("${lab.suppliers}") String url) {
    return builder.baseUrl(url).build();
  }

  /**
   * Keeps the finished spans, for the sections that need no backend. Boot picks up every
   * SpanExporter bean.
   */
  @Component
  static class Finished implements SpanExporter {
    final List<SpanData> spans = new CopyOnWriteArrayList<>();

    @Override
    public CompletableResultCode export(Collection<SpanData> batch) {
      spans.addAll(batch);
      return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
      return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
      return CompletableResultCode.ofSuccess();
    }
  }

  /** The JDBC library of OpenTelemetry instead of datasource-micrometer. */
  @Bean
  @ConditionalOnBooleanProperty("lab.otel-jdbc")
  static BeanPostProcessor otelJdbc(ObjectProvider<OpenTelemetry> openTelemetry) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String name) {
        return bean instanceof DataSource ds
            ? JdbcTelemetry.create(openTelemetry.getObject()).wrap(ds)
            : bean;
      }
    };
  }

  @RestController
  static class Api {
    final Search search;
    final Tracer tracer;

    Api(Search search, Tracer tracer) {
      this.search = search;
      this.tracer = tracer;
    }

    @PostMapping("/quotes")
    Map<String, Object> quotes(
        @RequestParam String from,
        @RequestParam(defaultValue = "CONTEXT_EXECUTOR") Handover handover)
        throws Exception {
      log.info("quote request from {}", from);
      search.search(from, handover);
      return Map.of("trace", tracer.currentSpan().context().traceId());
    }

    @GetMapping("/ping")
    String ping() {
      return tracer.currentSpan().context().traceId();
    }
  }

  @Component
  static class Search {
    final ObservationRegistry observations;
    final Tracer tracer;
    final RestClient suppliers;
    final JdbcClient db;

    /** What the log would show at the start of a supplier task, by path. */
    final Map<String, String> logged = new ConcurrentHashMap<>(),
        loggedAfter = new ConcurrentHashMap<>();

    final ExecutorService plain = Executors.newVirtualThreadPerTaskExecutor();
    final ExecutorService wrapped =
        ContextExecutorService.wrap(plain, ContextSnapshotFactory.builder().build());
    final SimpleAsyncTaskExecutor decorated = new SimpleAsyncTaskExecutor("decorated-");

    Search(ObservationRegistry observations, Tracer tracer, RestClient suppliers, JdbcClient db) {
      this.observations = observations;
      this.tracer = tracer;
      this.suppliers = suppliers;
      this.db = db;
      decorated.setVirtualThreads(true);
      decorated.setTaskDecorator(new ContextPropagatingTaskDecorator());
      db.sql("create table if not exists quote(id identity primary key, origin varchar(8))")
          .update();
    }

    void search(String from, Handover handover) throws Exception {
      Observation.createNotStarted("quote.search", observations)
          .lowCardinalityKeyValue("channel", "web") // a handful of values: metric and span
          .highCardinalityKeyValue("route", from + "-TPE") // thousands of values: span only
          .observeChecked(() -> {
            for (Future<?> f :
                List.of(
                    submit("alpha", from, handover),
                    submit("beta", from, handover),
                    submit("gamma", from, handover))) f.get();
            db.sql("insert into quote(origin) values (?)").param(from).update();
            db.sql("select count(*) from quote where origin = ?")
                .param(from)
                .query(Integer.class)
                .single();
            return null;
          });
    }

    private Future<?> submit(String supplier, String from, Handover handover) {
      Callable<?> call =
          () -> {
            logged.put(supplier, String.valueOf(MDC.get("traceId")));
            log.info("calling {}", supplier);
            var body =
                suppliers
                    .get()
                    .uri("/{s}/search?from={from}", supplier, from)
                    .retrieve()
                    .body(String.class);
            loggedAfter.put(supplier, String.valueOf(MDC.get("traceId")));
            log.info("called {}", supplier);
            return body;
          };
      return switch (handover) {
        case PLAIN -> plain.submit(call);
        case SUPPLY_ASYNC ->
            CompletableFuture.supplyAsync(() -> {
              try {
                return call.call();
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });
        case MDC_BY_HAND -> {
          var mdc = MDC.getCopyOfContextMap(); // the way of lesson 8
          yield plain.submit(() -> {
            MDC.setContextMap(mdc);
            try {
              return call.call();
            } finally {
              MDC.clear();
            }
          });
        }
        case CONTEXT_EXECUTOR -> wrapped.submit(call);
        case TASK_DECORATOR -> {
          var task = new FutureTask<>(call);
          decorated.execute(task);
          yield task;
        }
      };
    }
  }

  @Component
  static class Annotated {
    @Observed(name = "quote.annotated", contextualName = "annotated search")
    public void run() {}
  }
}
