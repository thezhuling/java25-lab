package lab.records;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import lab.records.broken.RecordEntity;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.apache.ibatis.session.SqlSessionFactory;
import org.hibernate.cfg.Configuration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import tools.jackson.databind.json.JsonMapper;

/** Where can a record replace a Lombok class? Every line prints what really happened. Run with bin/lesson 01-records. */
@SpringBootApplication
@EnableConfigurationProperties(Records.SupplierProps.class)
public class Records {
    @Data
    @AllArgsConstructor
    static class LombokOffer { private String supplier; private String flightNo; }
    record Offer(String supplier, String flightNo) {
        Offer withSupplier(String s) { return new Offer(s, flightNo); }
    }
    record Leaky(List<String> names) {}
    record Tight(List<String> names) { Tight { names = List.copyOf(names); } }

    record Query(String from, int adults) {}
    record SafeQuery(String from, Integer adults) { SafeQuery { adults = adults == null || adults < 1 ? 1 : adults; } }
    @Data
    static class LombokQuery { private String from; private int adults; }

    @ConfigurationProperties("lab.supplier")
    record SupplierProps(String url, List<String> names, @DefaultValue("2s") java.time.Duration readTimeout) {}

    public static void main(String[] args) {
        section("1 mutable data");
        var a = new LombokOffer(null, "XA1");
        var set = new HashSet<>(List.of(a));
        a.setSupplier("alpha");
        show("P1 @Data in a HashSet, changed afterwards: contains", () -> set.contains(a));
        var r = new Offer(null, "XA1");
        show("P1 record: a changed copy, the original", () -> r.withSupplier("alpha") + "  " + r);
        var names = new ArrayList<>(List.of("alpha"));
        var leaky = new Leaky(names);
        var tight = new Tight(names);
        names.add("intruder");
        show("P2 record holding the caller's list", () -> leaky);
        show("P2 record with List.copyOf", () -> tight);
        show("P2 List.copyOf and a null list", () -> new Tight(null));

        try (var ctx = SpringApplication.run(Records.class, args)) {
            section("2 Jackson 3");
            var json = ctx.getBean(JsonMapper.class);
            show("P3 write", () -> json.writeValueAsString(new Query("HKG", 2)));
            show("P3 read", () -> json.readValue("{\"from\":\"HKG\",\"adults\":2}", Query.class));
            for (var body : List.of("{\"from\":\"HKG\"}", "{\"from\":\"HKG\",\"adults\":null}")) {
                show("P4 class,  int      " + body, () -> json.readValue(body, LombokQuery.class));
                show("P4 record, int      " + body, () -> json.readValue(body, Query.class));
                show("P4 record, Integer  " + body, () -> json.readValue(body, SafeQuery.class));
            }

            section("3 Spring Data JPA");
            var rows = ctx.getBean(Rows.class);
            var row = new OfferRow();
            row.setSupplier("alpha"); row.setFlightNo("XA1"); row.setPrice(new BigDecimal("894.30"));
            row.setRoute(new OfferRow.Route("HKG", "TPE"));
            rows.save(row);
            show("P5 derived query returning a record", () -> rows.findBySupplier("alpha"));
            show("P5 JPQL without select new", () -> rows.pricesOf("alpha"));
            show("P7 record as @Embeddable, read back", () -> rows.findById(row.getId()).orElseThrow().getRoute());
            var cfg = new Configuration().addAnnotatedClass(RecordEntity.class)
                    .setProperty("hibernate.connection.url", "jdbc:h2:mem:broken").setProperty("hibernate.hbm2ddl.auto", "create-drop");
            show("P6 @Entity record", () -> {
                try (var sf = cfg.buildSessionFactory()) {
                    show("P6   startup", () -> "no error");
                    show("P6   persist", () -> { sf.inTransaction(s -> s.persist(new RecordEntity(1L, "a"))); return "ok"; });
                    show("P6   find", () -> sf.fromTransaction(s -> s.find(RecordEntity.class, 1L)));
                    return "session factory was built";
                }
            });

            section("4 MyBatis");
            var mapper = ctx.getBean(RouteMapper.class);
            show("P8 columns in constructor order", mapper::inOrder);
            show("P8 columns swapped, default settings", mapper::swapped);
            ctx.getBean(SqlSessionFactory.class).getConfiguration().setArgNameBasedConstructorAutoMapping(true);
            show("P8 columns swapped, matched by name", mapper::swappedByName);

            section("5 configuration");
            show("P9 @ConfigurationProperties record", () -> ctx.getBean(SupplierProps.class));
        }
    }

    static void section(String s) { System.out.println("\n== " + s); }

    static void show(String what, Callable<?> c) {
        String out;
        try { out = String.valueOf(c.call()); }
        catch (Throwable t) {
            var root = t;
            while (root.getCause() != null) root = root.getCause();
            out = "ERROR " + root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage()).lines().findFirst().orElse("");
        }
        System.out.printf("%-72s -> %s%n", what, out);
    }
}
