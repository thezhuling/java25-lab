package lab.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Where does a value come from, and what happens when a certificate changes while the application runs?
 * Every row is a JVM of its own. LAB_CHECK=modern/target/modern.jar checks a solution of the exercise instead.
 */
public class Config {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            var rest = List.of(args).subList(1, args.length).toArray(String[]::new);
            switch (args[0]) {
                case "properties" -> PropertiesApp.run(rest);
                case "record" -> Records.run(rest);
                case "jdbc" -> Jdbc.run(rest);
                case "rotate" -> Tls.rotate();
                case "half" -> Tls.halfReplaced(rest[0]);
                default -> throw new IllegalArgumentException(args[0]);
            }
            return;
        }
        if (System.getenv("LAB_CHECK") != null) { ModernCheck.run(Path.of(System.getenv("LAB_CHECK")).toAbsolutePath()); return; }
        long t0 = System.nanoTime();
        certificates();
        precedence();
        shapes();
        records();
        connectionDetails();
        System.out.printf("%ntotal %d s%n", (System.nanoTime() - t0) / 1_000_000_000);
    }

    // --- required 1

    static void certificates() throws Exception {
        section("1 (required) new certificate files under a running server, quiet period 3 s");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // mostly waiting for the file watcher, so side by side
            var rotate = executor.submit(() -> new Child("rotate").run());
            var loose = executor.submit(() -> new Child("half", "false").run());
            var verified = executor.submit(() -> new Child("half", "true").run());
            rotate.get().lines().forEach(System.out::println);
            System.out.println("\nonly the certificate file is replaced, the key follows later");
            for (var half : List.of(loose, verified)) half.get().lines().forEach(System.out::println);
        }
    }

    // --- required 2

    /** The value of demo.value is the name of its place, so the answer names the winner. */
    static final List<String> PLACES = List.of("command line", "SPRING_APPLICATION_JSON", "system property", "environment variable",
            "file imported on the command line", "outside application-prod.yml", "outside application.yml", "inside application-prod.yml",
            "file imported by inside application.yml", "inside application.yml", "@PropertySource", "default properties");

    static void precedence() throws Exception {
        section("2 (required) demo.value in 12 places, the winner is taken away each time");
        var left = new ArrayList<>(PLACES);
        for (int i = 1; !left.isEmpty(); i++) {
            var result = everywhere(left).run();
            if (i == 1) {
                System.out.println("P1 all property sources that know the key, in the order Spring asks them");
                result.lines().stream().filter(l -> l.startsWith("source ")).forEach(l -> System.out.println("P1   " + l.substring(7)));
            }
            var winner = result.first();
            System.out.printf("P1 %2d. %s%n", i, winner);
            if (!left.remove(winner)) throw new IllegalStateException("unknown winner " + winner);
        }
        System.out.println("P2 two pairs alone");
        for (var pair : List.of(List.of("outside application.yml", "inside application-prod.yml"),
                List.of("inside application-prod.yml", "file imported by inside application.yml")))
            System.out.printf("P2 %-45s | %-40s -> %s%n", pair.get(0), pair.get(1), everywhere(pair).run().first());
    }

    static Child everywhere(List<String> places) {
        var child = new Child("properties", "--spring.profiles.active=prod").arg("--spring.config.import=optional:file:./from-args.yml")
                // the import comes first and the key after it, the imported file still wins
                .inside("application.yml", "spring.config.import: optional:classpath:imported.yml");
        for (var place : places) {
            var yaml = "demo.value: \"" + place + "\"";
            switch (place) {
                case "command line" -> child.arg("--demo.value=" + place);
                case "SPRING_APPLICATION_JSON" -> child.env("SPRING_APPLICATION_JSON", "{\"demo.value\":\"" + place + "\"}");
                case "system property" -> child.system("demo.value", place);
                case "environment variable" -> child.env("DEMO_VALUE", place);
                case "file imported on the command line" -> child.outside("from-args.yml", yaml);
                case "outside application-prod.yml" -> child.outside("application-prod.yml", yaml);
                case "outside application.yml" -> child.outside("application.yml", yaml);
                case "inside application-prod.yml" -> child.inside("application-prod.yml", yaml);
                case "file imported by inside application.yml" -> child.inside("imported.yml", yaml);
                case "inside application.yml" -> child.inside("application.yml", yaml);
                case "@PropertySource" -> child.inside("source.properties", "demo.value=" + place);
                case "default properties" -> child.system("lab.defaults", place);
                default -> throw new IllegalArgumentException(place);
            }
        }
        return child;
    }

    static void shapes() throws Exception {
        section("3 lists, maps and names");
        var rows = new LinkedHashMap<String, Child>();
        var inside = "demo:\n  tags: [a, b, c]\n  limits: {alpha: 1, alphaBeta: 2}";
        rows.put("P3 inside only", new Child("properties").inside("application.yml", inside));
        rows.put("P3 + outside tags: [x], limits: {alpha: 9, beta: 3}", new Child("properties").inside("application.yml", inside)
                .outside("application.yml", "demo:\n  tags: [x]\n  limits: {alpha: 9, beta: 3}"));
        rows.put("P3 + DEMO_TAGS_0=z, DEMO_LIMITS_ALPHABETA=5", new Child("properties").inside("application.yml", inside)
                .env("DEMO_TAGS_0", "z").env("DEMO_LIMITS_ALPHABETA", "5"));
        rows.put("P3 name DEMO_MAXIDLETIME", new Child("properties").env("DEMO_MAXIDLETIME", "7s"));
        rows.put("P3 name DEMO_MAX_IDLE_TIME", new Child("properties").env("DEMO_MAX_IDLE_TIME", "7s"));
        rows.put("P3 name demo.max-idle-time in yml", new Child("properties").inside("application.yml", "demo.max-idle-time: 7s"));
        rows.put("P3 name demo.maxIdleTime in yml", new Child("properties").inside("application.yml", "demo.maxIdleTime: 7s"));
        print(rows, r -> List.of(r.lines().getLast()));
    }

    // --- demos

    static void records() throws Exception {
        section("4 records: missing, wrong and misspelled values");
        var rows = new LinkedHashMap<String, Child>();
        rows.put("P4 plain, nothing set", new Child("record", "Plain"));
        rows.put("P4 plain, timeouts.read=2 and =2s", new Child("record", "Plain", "--shop.timeouts.read=2", "--shop.filled.read=2s"));
        rows.put("P4 @Validated, url missing", new Child("record", "Checked"));
        rows.put("P4 @Validated, max-concurrency=many", new Child("record", "Checked", "--shop.url=http://x", "--shop.max-concurrency=many"));
        rows.put("P5 nested limits.burst=0, no @Valid", new Child("record", "Checked", "--shop.url=http://x", "--shop.limits.burst=0"));
        rows.put("P5 nested limits.burst=0, @Valid", new Child("record", "Cascading", "--shop.url=http://x", "--shop.limits.burst=0"));
        rows.put("P6 typo on the command line", new Child("record", "Checked", "--shop.url=http://x", "--shop.max-concurency=5"));
        rows.put("P6 ignoreUnknownFields=false, command line", new Child("record", "Strict", "--shop.max-concurency=5"));
        rows.put("P6 ignoreUnknownFields=false, application.yml", new Child("record", "Strict").inside("application.yml", "shop.max-concurency: 5"));
        rows.put("P6 ignoreUnknownFields=false, environment", new Child("record", "Strict").env("SHOP_MAXCONCURENCY", "5"));
        rows.put("P6 ignoreUnknownFields=false, system property", new Child("record", "Strict").system("shop.max-concurency", "5"));
        print(rows, r -> r.failure() == null ? List.of("started  " + r.first()) : r.failure());
    }

    static void connectionDetails() throws Exception {
        section("5 a JdbcConnectionDetails bean and spring.datasource.*");
        var rows = new LinkedHashMap<String, Child>();
        var hikariUrl = "--spring.datasource.hikari.jdbc-url=jdbc:h2:mem:from-hikari-property";
        rows.put("P9 properties only", new Child("jdbc", "Nothing"));
        rows.put("P9 own JdbcConnectionDetails", new Child("jdbc", "OwnDetails"));
        rows.put("P9 own details and own DataSource", new Child("jdbc", "OwnDetailsAndDataSource"));
        rows.put("P9 properties + hikari.jdbc-url", new Child("jdbc", "Nothing", hikariUrl));
        rows.put("P9 own details + hikari.jdbc-url", new Child("jdbc", "OwnDetails", hikariUrl));
        print(rows, Child.Result::lines);
    }

    interface View { List<String> of(Child.Result r); }

    /** Runs the rows side by side and prints them in order. */
    static void print(Map<String, Child> rows, View view) throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var running = new LinkedHashMap<String, Future<Child.Result>>();
            rows.forEach((name, child) -> running.put(name, executor.submit(child::run)));
            for (var r : running.entrySet()) {
                var lines = view.of(r.getValue().get());
                System.out.printf("%-52s %s%n", r.getKey(), lines.isEmpty() ? "" : lines.getFirst());
                lines.stream().skip(1).forEach(l -> System.out.printf("%-52s %s%n", "", l));
            }
        }
    }

    static void section(String s) { System.out.println("\n== " + s); }
}
