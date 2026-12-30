package lab.aot;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The service under test: JSON in, a transaction with eleven inserts, JSON out. */
@SpringBootApplication
public class App {
  static final int OFFERS = 10;

  record Query(String from, String to, LocalDate departDate, int adults) {}

  record Offer(String flightNo, String cabin, BigDecimal price, LocalDateTime departAt) {}

  record Quote(Long id, String from, String to, LocalDate departDate, List<Offer> offers) {}

  @Entity(name = "quotes")
  static class QuoteRow {
    @Id @GeneratedValue Long id;
    String origin;
    String destination;
    LocalDate departDate;

    @OneToMany(cascade = CascadeType.ALL)
    List<OfferRow> offers = new ArrayList<>();
  }

  @Entity(name = "offers")
  static class OfferRow {
    @Id @GeneratedValue Long id;
    String flightNo;
    String cabin;
    BigDecimal price;
    LocalDateTime departAt;
  }

  @Service
  static class Store {
    private final Quotes quotes;

    Store(Quotes quotes) {
      this.quotes = quotes;
    }

    @Transactional
    public Quote search(Query q) {
      var row = new QuoteRow();
      row.origin = q.from();
      row.destination = q.to();
      row.departDate = q.departDate();
      IntStream.range(0, OFFERS)
          .forEach(i -> {
            var o = new OfferRow();
            o.flightNo = "XA" + (100 + i);
            o.cabin = "ECONOMY";
            o.price = BigDecimal.valueOf(50_050 + i * 137L, 2);
            o.departAt = q.departDate().atTime(8, i);
            row.offers.add(o);
          });
      return answer(quotes.save(row));
    }

    @Transactional(readOnly = true)
    public Quote find(long id) {
      return quotes.findById(id).map(Store::answer).orElseThrow();
    }

    private static Quote answer(QuoteRow row) {
      return new Quote(
          row.id,
          row.origin,
          row.destination,
          row.departDate,
          row.offers.stream()
              .map(o -> new Offer(o.flightNo, o.cabin, o.price, o.departAt))
              .sorted((a, b) -> a.price().compareTo(b.price()))
              .toList());
    }
  }

  @RestController
  static class Api {
    private final Store store;

    Api(Store store) {
      this.store = store;
    }

    @PostMapping("/quotes")
    Quote search(@RequestBody Query query) {
      return store.search(query);
    }

    @GetMapping("/quotes/{id}")
    Quote find(@PathVariable long id) {
      return store.find(id);
    }
  }

  @EventListener
  void ready(ApplicationReadyEvent event) {
    if (event.getApplicationContext() instanceof ServletWebServerApplicationContext web)
      System.out.println("READY " + web.getWebServer().getPort());
  }

  public static void main(String... args) {
    var properties =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--server.tomcat.max-keep-alive-requests=-1",
                "--spring.datasource.url="
                    + (args.length == 0 ? "jdbc:h2:mem:lab" : "jdbc:nothing"),
                "--spring.jpa.hibernate.ddl-auto=create",
                "--spring.jpa.open-in-view=false",
                "--spring.main.banner-mode=off",
                "--logging.level.root=error"));
    SpringApplication.run(App.class, properties.toArray(String[]::new));
  }
}
