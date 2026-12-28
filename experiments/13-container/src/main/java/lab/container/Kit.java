package lab.container;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.function.Consumer;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts small applications in this JVM and keeps their log in memory. */
class Kit {
    static final ListAppender<ILoggingEvent> LOG = new ListAppender<>();

    static void captureLogs() {
        System.setProperty("org.springframework.boot.logging.LoggingSystem", "none");
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        LOG.setContext(context);
        LOG.list = new java.util.concurrent.CopyOnWriteArrayList<>();
        LOG.start();
        var root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        root.addAppender(LOG);
    }

    static ConfigurableApplicationContext start(List<Class<?>> sources, String... args) {
        LOG.list.clear();
        var app = new SpringApplication(sources.toArray(Class[]::new));
        app.setBannerMode(Banner.Mode.OFF);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setRegisterShutdownHook(false);
        return app.run(args);
    }

    /** Starts, hands over the context, closes. A failed start is printed the way a developer would see it. */
    static void with(String id, String what, List<Class<?>> sources, Consumer<ConfigurableApplicationContext> body, String... args) {
        try (var context = start(sources, args)) {
            body.accept(context);
        } catch (Exception e) {
            line(id, what, "STARTUP FAILED");
            explain(e);
        }
    }

    /** The report of Boot's failure analyzers if there is one, otherwise the exception and its root cause. */
    static void explain(Exception e) {
        var report = LOG.list.stream().map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains("APPLICATION FAILED TO START")).findFirst();
        if (report.isPresent()) {
            report.get().lines().filter(l -> !l.isBlank() && !l.startsWith("*") && !l.startsWith("APPLICATION")).forEach(l -> System.out.println("       | " + l.strip()));
            return;
        }
        System.out.println("       | (no failure analysis) " + shorten(e));
        Throwable root = e;
        while (root.getCause() != null) root = root.getCause();
        if (root != e) System.out.println("       | root cause: " + shorten(root));
    }

    static String shorten(Throwable t) {
        var m = t.getClass().getSimpleName() + ": " + t.getMessage();
        return m.length() > 420 ? m.substring(0, 420) + "..." : m;
    }

    static void line(String id, String what, Object result) {
        System.out.printf("%-5s %-60s %s%n", id, what, result);
    }

    static void section(String title) {
        System.out.println("\n=== " + title);
    }
}
