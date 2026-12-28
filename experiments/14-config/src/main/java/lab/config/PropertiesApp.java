package lab.config;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;

@Configuration(proxyBeanMethods = false)
@PropertySource(value = "classpath:source.properties", ignoreResourceNotFound = true)
@EnableConfigurationProperties(PropertiesApp.Demo.class)
class PropertiesApp {
    @ConfigurationProperties("demo")
    record Demo(List<String> tags, Map<String, Integer> limits, String maxIdleTime) {}

    @Value("${demo.max-idle-time:-}") String kebab;
    @Value("${demo.maxIdleTime:-}") String camel;

    static void run(String... args) {
        var app = application(PropertiesApp.class);
        var defaults = System.getProperty("lab.defaults");
        if (defaults != null) app.setDefaultProperties(Map.of("demo.value", defaults));
        try (var context = app.run(args)) {
            var environment = context.getEnvironment();
            System.out.println("R " + environment.getProperty("demo.value"));
            for (var source : environment.getPropertySources()) {
                // the first source is Boot's view of all the others
                if (source.getName().equals("configurationProperties") || source.getProperty("demo.value") == null) continue;
                var origin = OriginLookup.getOrigin(source, "demo.value");
                System.out.printf("R source %-42s [%s] origin %s%n", source.getProperty("demo.value"), source.getName(), origin);
            }
            var bean = context.getBean(PropertiesApp.class);
            System.out.printf("R %s  @Value max-idle-time %s, maxIdleTime %s%n", context.getBean(Demo.class), bean.kebab, bean.camel);
        }
    }

    static SpringApplication application(Class<?> config) {
        var app = new SpringApplication(config);
        app.setWebApplicationType(WebApplicationType.NONE);
        return app;
    }
}
