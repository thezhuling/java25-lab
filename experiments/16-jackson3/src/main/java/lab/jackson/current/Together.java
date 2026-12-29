package lab.jackson.current;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.Collectors;
import lab.jackson.shared.Models;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jackson.JacksonComponent;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;

/** Jackson 2 and 3 in one application, with or without spring-boot-jackson2 on the classpath. */
public class Together {
  static final String MODULE =
      "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration";

  @Configuration
  @EnableAutoConfiguration
  @Import(MoneySerializer.class)
  static class App {
    /** Replaces Jackson2ObjectMapperBuilderCustomizer. */
    @Bean
    JsonMapperBuilderCustomizer three() {
      return builder -> builder.enable(SerializationFeature.WRITE_SINGLE_ELEM_ARRAYS_UNWRAPPED);
    }
  }

  /** Replaces @JsonComponent. The base class was JsonSerializer. */
  @JacksonComponent
  static class MoneySerializer extends ValueSerializer<Models.FinalMoney> {
    @Override
    public void serialize(
        Models.FinalMoney value, JsonGenerator gen, SerializationContext context) {
      gen.writeString("CNY " + value.amount);
    }
  }

  /** Loaded only when the module is there. */
  @Configuration
  static class WithModule {
    @Bean
    org.springframework.boot.jackson2.autoconfigure.Jackson2ObjectMapperBuilderCustomizer two() {
      return builder ->
          builder.featuresToEnable(
              com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
    }
  }

  @Configuration
  static class NeedsJackson2 {
    @Bean
    Object client(com.fasterxml.jackson.databind.ObjectMapper mapper) {
      return mapper;
    }
  }

  public static void main(String[] args) throws Exception {
    boolean module = present(MODULE);
    System.out.println("P9 spring-boot-jackson2 on the classpath: " + module);
    try (var context = module ? run(App.class, WithModule.class) : run(App.class)) {
      System.out.println(
          "P9   beans of the Jackson 3 JsonMapper: "
              + context.getBeanNamesForType(JsonMapper.class).length
              + ", of the Jackson 2 ObjectMapper: "
              + context.getBeanNamesForType(com.fasterxml.jackson.databind.ObjectMapper.class)
                  .length);
      var three = context.getBean(JsonMapper.class);
      var one = new String[] {"x"};
      System.out.println(
          "P9   injected Jackson 3: "
              + three.writeValueAsString(new Models.FinalMoney())
              + " "
              + three.writeValueAsString(one));
      if (module) {
        var two = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
        System.out.println(
            "P9   injected Jackson 2: "
                + two.writeValueAsString(new Models.FinalMoney()).replace("\n", "\\n")
                + " "
                + two.writeValueAsString(one));
      }
    }
    try (var _ = run(App.class, NeedsJackson2.class)) {
      System.out.println("P9   a bean that wants the Jackson 2 ObjectMapper: started");
    } catch (Exception e) {
      System.out.println(
          "P9   a bean that wants the Jackson 2 ObjectMapper: " + e.getClass().getSimpleName());
    }
    if (module) return;
    System.out.println(
        "P9   without Spring, new com.fasterxml ObjectMapper(): "
            + new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(new Models.Order()));
    System.out.println(
        "P9   broken JSON inside catch (IOException), Jackson 2: "
            + caught(() -> new com.fasterxml.jackson.databind.ObjectMapper().readTree("{")));
    System.out.println(
        "P9   broken JSON inside catch (IOException), Jackson 3: "
            + caught(() -> JsonMapper.shared().readTree("{")));
    System.out.println(
        "P9   JacksonException extends "
            + JacksonException.class.getSuperclass().getSimpleName()
            + ", in Jackson 2 "
            + com.fasterxml.jackson.core.JacksonException.class.getSuperclass().getSimpleName());
    System.out.println(
        "     methods that change an existing mapper, Jackson 2: "
            + changing(com.fasterxml.jackson.databind.ObjectMapper.class)
            + ", Jackson 3: "
            + changing(JsonMapper.class));
  }

  interface Call {
    Object run() throws Exception;
  }

  static String caught(Call call) throws Exception {
    try {
      try {
        return "read " + call.run();
      } catch (IOException e) {
        return "caught " + e.getClass().getSimpleName();
      }
    } catch (RuntimeException e) {
      return "NOT caught, " + e.getClass().getSimpleName() + " goes on";
    }
  }

  static String changing(Class<?> mapper) {
    var names =
        Arrays.stream(mapper.getMethods())
            .map(m -> m.getName())
            .filter(
                n -> n.matches("(set|enable|disable|configure|register(?!ed)|addMixIn|activate).*"))
            .collect(Collectors.toSet());
    return names.size()
        + (names.isEmpty()
            ? ""
            : ", among them "
                + names.stream()
                    .filter(n -> n.matches("setDateFormat|registerModule|configure"))
                    .sorted()
                    .toList());
  }

  static boolean present(String name) {
    try {
      Class.forName(name);
      return true;
    } catch (ClassNotFoundException e) {
      return false;
    }
  }

  static org.springframework.context.ConfigurableApplicationContext run(Class<?>... sources) {
    var app = new SpringApplication(sources);
    app.setWebApplicationType(WebApplicationType.NONE);
    app.setLogStartupInfo(false);
    return app.run("--spring.main.banner-mode=off", "--logging.level.root=off");
  }
}
