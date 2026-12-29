package lab.container;

import ch.qos.logback.classic.Level;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.DefaultResourceLoader;

/** Starts only the package lab.modern.alarm of the learner's classes, without web and database. */
class ExerciseCheck {
  static final String PACKAGE = "lab.modern.alarm", TYPE = PACKAGE + ".SupplierAlarm";
  static ClassLoader loader;

  @Configuration(proxyBeanMethods = false)
  @ComponentScan(PACKAGE)
  static class Scan {}

  static boolean passed = true;

  static boolean run(Path classes) throws Exception {
    loader =
        new URLClassLoader(
            new URL[] {classes.toUri().toURL()}, ExerciseCheck.class.getClassLoader());
    Thread.currentThread().setContextClassLoader(loader);
    try {
      loader.loadClass(TYPE);
    } catch (ClassNotFoundException e) {
      check("class " + TYPE + " exists", false, "");
      return finish();
    }
    beans("three suppliers, three alarms", List.of("alpha", "beta", "gamma"));
    beans("five suppliers, five alarms", List.of("alpha", "beta", "gamma", "delta", "epsilon"));
    beans("none configured, starts without alarms", List.of());
    try (var c = start(List.of("alpha=2", "beta=3"))) {
      var definitions = c.getBeanFactory();
      check(
          "registered by a BeanRegistrar",
          List.of("alphaAlarm", "betaAlarm").stream()
              .allMatch(n ->
                  definitions.containsBeanDefinition(n)
                      && definitions.getBeanDefinition(n).getSource() instanceof Class<?> s
                      && BeanRegistrar.class.isAssignableFrom(s)),
          "");
      if (!c.containsBean("alphaAlarm") || !c.containsBean("betaAlarm")) return finish();
      var beta = c.getBean("betaAlarm");
      fail(beta, 2);
      check("beta=3, silent after 2 failures", warnings().isEmpty(), warnings());
      fail(beta, 1);
      check(
          "one WARN at the third, with supplier=beta failures=3",
          warnings().size() == 1 && warnings().getFirst().contains("supplier=beta failures=3"),
          warnings());
      fail(beta, 2);
      check("no second WARN while it keeps failing", warnings().size() == 1, warnings());
      record(beta, false);
      fail(beta, 3);
      check("a success starts the count again", warnings().size() == 2, warnings());
      Kit.LOG.list.clear();
      fail(c.getBean("alphaAlarm"), 2);
      check(
          "alpha=2 counts on its own",
          warnings().size() == 1 && warnings().getFirst().contains("supplier=alpha failures=2"),
          warnings());
    }
    try (var c = start(List.of("beta=1000"));
        var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var beta = c.getBean("betaAlarm");
      IntStream.range(0, 1000)
          .mapToObj(i ->
              pool.submit(() -> {
                fail(beta, 1);
                return null;
              }))
          .toList()
          .forEach(f -> {
            try {
              f.get();
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
      check("1000 failures from 1000 threads, one WARN", warnings().size() == 1, warnings());
    }
    try (var c = start(List.of("alpha=abc"))) {
      check("fail-threshold=abc stops the start", false, "started");
    } catch (Exception e) {
      var report =
          String.join("\n", Kit.LOG.list.stream().map(l -> l.getFormattedMessage()).toList());
      check(
          "fail-threshold=abc stops the start and is named",
          report.contains("supplier.alarm.alpha.fail-threshold"),
          Kit.shorten(e));
    }
    return finish();
  }

  static void beans(String what, List<String> names) throws Exception {
    var expected = new TreeSet<>(names.stream().map(n -> n + "Alarm").toList());
    try (var c = start(names.stream().map(n -> n + "=3").toList())) {
      var found = new TreeSet<>(Set.of(c.getBeanNamesForType(loader.loadClass(TYPE))));
      check(what, found.equals(expected), found);
    } catch (Exception e) {
      check(what, false, Kit.shorten(e));
    }
  }

  static ConfigurableApplicationContext start(List<String> thresholds) {
    Kit.LOG.list.clear();
    var app = new SpringApplication(new DefaultResourceLoader(loader), Scan.class);
    app.setMainApplicationClass(ExerciseCheck.class);
    app.setBannerMode(Banner.Mode.OFF);
    app.setWebApplicationType(WebApplicationType.NONE);
    app.setRegisterShutdownHook(false);
    // the application.yml of modern is on the classpath of the learner's classes, but must not
    // decide the result
    return app.run(
        Stream.concat(
                Stream.of("--spring.config.location=optional:file:/nonexistent/"),
                thresholds.stream()
                    .map(t -> "--supplier.alarm." + t.replace("=", ".fail-threshold=")))
            .toArray(String[]::new));
  }

  static void fail(Object alarm, int times) throws Exception {
    for (int i = 0; i < times; i++) record(alarm, true);
  }

  static void record(Object alarm, boolean failed) throws Exception {
    var m = alarm.getClass().getDeclaredMethod("record", boolean.class);
    m.setAccessible(true);
    m.invoke(alarm, failed);
  }

  static List<String> warnings() {
    return Kit.LOG.list.stream()
        .filter(e -> e.getLevel() == Level.WARN)
        .map(e -> e.getFormattedMessage())
        .toList();
  }

  static void check(String what, boolean ok, Object detail) {
    passed &= ok;
    System.out.printf("%s  %s%s%n", ok ? "PASS" : "FAIL", what, ok ? "" : "   " + detail);
  }

  static boolean finish() {
    System.out.println(passed ? "EXERCISE PASSED" : "EXERCISE FAILED");
    return passed;
  }
}
