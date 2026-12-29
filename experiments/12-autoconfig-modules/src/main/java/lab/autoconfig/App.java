package lab.autoconfig;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The application of every child JVM, the same class files on Boot 2.7.18 and 4.2.1. It reports as
 * "@key=value". No component scan, so a starter can only get in through its registration file.
 */
@Configuration
@EnableAutoConfiguration
public class App {
  /**
   * The first argument lists extra configuration classes, "-" for none. The rest goes to Spring.
   */
  public static void main(String[] args) throws Exception {
    var sources = new ArrayList<Class<?>>(List.of(App.class));
    for (var name : args[0].split(","))
      if (!name.equals("-")) sources.add(Class.forName("lab.autoconfig.Extra$" + name));
    var app = new SpringApplication(sources.toArray(Class[]::new));
    app.setWebApplicationType(WebApplicationType.NONE);
    try (var context = app.run(List.of(args).subList(1, args.length).toArray(String[]::new))) {
      report(context);
    }
  }

  static void report(ConfigurableApplicationContext context) throws Exception {
    var loader = App.class.getClassLoader();
    var candidates = new ArrayList<String>();
    ImportCandidates.load(AutoConfiguration.class, loader).forEach(candidates::add);
    var evaluation = ConditionEvaluationReport.get(context.getBeanFactory());
    var mentioned = new ArrayList<>(evaluation.getConditionAndOutcomesBySource().keySet());
    mentioned.addAll(evaluation.getUnconditionalClasses());
    mentioned.addAll(evaluation.getExclusions());

    say(
        "files",
        Collections.list(
                loader.getResources(
                    "META-INF/spring/" + AutoConfiguration.class.getName() + ".imports"))
            .size());
    say("candidates", candidates.size());
    var active = candidates.stream().filter(context::containsBeanDefinition).sorted().toList();
    say("active", active.size());
    say("activeNames", String.join(",", active));
    say(
        "reportMentionsFlyway",
        mentioned.stream().filter(s -> s.toLowerCase().contains("flyway")).count());
    say("exclusions", evaluation.getExclusions());
    say("flyway", context.getBeanNamesForType(Flyway.class).length);
    say("clocks", context.getBeanNamesForType(Clock.class).length);
    say(
        "clockConfigs",
        context.getBeanNamesForType(lab.starter.ClockAutoConfiguration.class).length);
    say("afterOldName", context.containsBean("afterOldName"));
    say("afterNewName", context.containsBean("afterNewName"));
    say("lab.default", context.getEnvironment().getProperty("lab.default"));
    say(
        "excludeCheck",
        context.containsBean("excludeCheck")
            ? context.getBean("excludeCheck").getClass().getName()
            : "none");

    var found = context.getBeansOfType(DataSource.class);
    say(
        "dataSource",
        found.isEmpty() ? "none" : found.values().iterator().next().getClass().getSimpleName());
    if (!found.isEmpty()) database(context, found.values().iterator().next());
  }

  static void database(ConfigurableApplicationContext context, DataSource dataSource)
      throws Exception {
    var jdbc =
        new JdbcTemplate(dataSource); // its first query is also the warm-up of the lazy proxy
    say(
        "table",
        jdbc.queryForObject(
            "select count(*) from information_schema.tables where table_name = 'QUOTE'",
            Integer.class));
    say("hikariBeans", context.getBeanNamesForType(HikariDataSource.class).length);
    var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
    new TransactionTemplate(new DataSourceTransactionManager(dataSource))
        .executeWithoutResult(tx -> {
          say("activeBeforeSql", pool.getActiveConnections());
          jdbc.queryForObject("select 1", Integer.class);
          say("activeAfterSql", pool.getActiveConnections());
        });
  }

  static void say(String key, Object value) {
    System.out.println("@" + key + "=" + value);
  }
}
