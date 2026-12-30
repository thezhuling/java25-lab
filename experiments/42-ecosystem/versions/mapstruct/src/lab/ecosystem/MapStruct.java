package lab.ecosystem;

import static lab.ecosystem.Report.*;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.spi.ToolProvider;
import lombok.Data;
import org.jspecify.annotations.Nullable;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Mappers that Maven compiled, then javac again with one processor missing each time. */
public class MapStruct {
  @Data
  public static class Entity {
    private Long id;
    private String route;
    private Integer price;
    private String supplierCode;
  }

  public record Fare(long id, String route, @Nullable Integer price, String supplier) {}

  public record Quote(long id, String route, int price) {}

  @Mapper(componentModel = "spring")
  public interface Fares {
    @Mapping(target = "supplier", source = "supplierCode")
    Fare toFare(Entity entity);

    @Mapping(target = "supplierCode", source = "supplier")
    Entity toEntity(Fare fare);

    Quote toQuote(Fare fare);
  }

  private static final String SOURCE =
      """
      package demo;
      public class Demo {
        @lombok.Data public static class Entity { private long id; private String route; }
        public record Fare(long id, String route) {}
        @org.mapstruct.Mapper(unmappedTargetPolicy = org.mapstruct.ReportingPolicy.ERROR)
        public interface Fares { Fare toFare(Entity e); }
        public static String run() {
          return String.valueOf(
              org.mapstruct.factory.Mappers.getMapper(Fares.class).toFare(new Entity()));
        }
      }
      """;

  /** The same mapping without Lombok, so that only MapStruct is missing. */
  private static final String PLAIN =
      SOURCE.replace(
          "@lombok.Data public static class Entity { private long id; private String route; }",
          "public record Entity(long id, String route) { public Entity() { this(0, null); } }");

  public static void main(String[] args) {
    try (var context = new AnnotationConfigApplicationContext()) {
      context.scan("lab.ecosystem");
      context.refresh();
      var fares = context.getBean(Fares.class);
      var entity = new Entity();
      entity.setId(7L);
      entity.setRoute("HKG-TPE");
      entity.setPrice(980);
      entity.setSupplierCode("alpha");
      need(
          "P9",
          "Lombok class to record, mapper injected as a Spring bean",
          () -> fares.toFare(entity),
          x -> x.equals(new Fare(7, "HKG-TPE", 980, "alpha")));
      need(
          "P9",
          "record to record, and back to the Lombok class",
          () -> fares.toQuote(fares.toFare(entity)) + " " + fares.toEntity(fares.toFare(entity)),
          x -> fares.toEntity(fares.toFare(entity)).equals(entity));
      info(
          "P9",
          "null price to an int component",
          () -> thrown(() -> fares.toQuote(new Fare(7, "HKG-TPE", null, "alpha"))));
    }
    var all = List.of("lombok", "lombok-mapstruct-binding", "mapstruct-processor");
    need("P9", "javac 25, all three on the processor path", () -> compile(SOURCE, all), ran());
    control(
        "P9",
        "javac 25, processors only on the classpath, no Lombok in the source",
        () -> compile(PLAIN, List.of()),
        x -> x.toString().startsWith("compiled, then"));
    control("P9", "the same with -proc:full", () -> compile(PLAIN, List.of(), "-proc:full"), ran());
    for (var order :
        List.of(
            List.of("lombok", "mapstruct-processor"),
            List.of("mapstruct-processor", "lombok"),
            List.of("mapstruct-processor", "lombok", "lombok-mapstruct-binding")))
      info("", "javac 25, processor path " + order, () -> compile(SOURCE, order));
  }

  private static java.util.function.Predicate<Object> ran() {
    return x -> x.toString().startsWith("compiled and ran");
  }

  /** Everything is always on the classpath; the processor path only when something is listed. */
  private static String compile(String source, List<String> processors, String... options)
      throws Exception {
    var temp = Files.createTempDirectory("lesson42-javac");
    try {
      var file = Files.writeString(temp.resolve("Demo.java"), source);
      var jars = Path.of(System.getProperty("lab.processors"));
      var classpath =
          System.getProperty("java.class.path")
              + File.pathSeparator
              + jars.resolve("mapstruct-processor.jar")
              + File.pathSeparator
              + jars.resolve("lombok-mapstruct-binding.jar");
      var arguments =
          new ArrayList<>(List.of("-d", temp.resolve("out").toString(), "-cp", classpath));
      if (!processors.isEmpty())
        arguments.addAll(
            List.of(
                "-processorpath",
                String.join(
                    File.pathSeparator,
                    processors.stream().map(p -> jars.resolve(p + ".jar").toString()).toList())));
      arguments.addAll(List.of(options));
      arguments.add(file.toString());
      var log = new StringWriter();
      var writer = new PrintWriter(log);
      var exit =
          ToolProvider.findFirst("javac")
              .orElseThrow()
              .run(writer, writer, arguments.toArray(String[]::new));
      if (exit != 0)
        return "javac failed: "
            + log.toString()
                .lines()
                .filter(l -> l.contains("error:"))
                .map(l -> l.replaceAll(".*error: ", ""))
                .findFirst()
                .orElse(log.toString());
      var urls = new java.net.URL[] {temp.resolve("out").toUri().toURL()};
      try (var loader = new URLClassLoader(urls, MapStruct.class.getClassLoader())) {
        var run = loader.loadClass("demo.Demo").getMethod("run");
        try {
          return "compiled and ran: " + run.invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) {
          return "compiled, then " + reason(e);
        }
      }
    } finally {
      try (var files = Files.walk(temp)) {
        for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
      }
    }
  }
}
