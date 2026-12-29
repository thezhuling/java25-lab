package lab.testing.app;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The application under test: one endpoint, one service, one table. */
@SpringBootApplication
public class App {}

@Entity
class Quote {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;

  String origin;

  Quote() {}

  Quote(String origin) {
    this.origin = origin;
  }
}

interface Quotes extends JpaRepository<Quote, Long> {}

@Service
class QuoteService {
  private final Quotes quotes;

  QuoteService(Quotes quotes) {
    this.quotes = quotes;
  }

  String origin(long id) {
    return quotes.findById(id).map(q -> q.origin).orElse(null);
  }
}

@RestController
class QuoteApi {
  record Answer(long id, String origin) {}

  private final QuoteService service;

  QuoteApi(QuoteService service) {
    this.service = service;
  }

  @GetMapping("/quotes/{id}")
  ResponseEntity<Answer> find(@PathVariable long id) {
    var origin = service.origin(id);
    return origin == null
        ? ResponseEntity.notFound().build()
        : ResponseEntity.ok(new Answer(id, origin));
  }

  @GetMapping("/boom")
  String boom() {
    throw new IllegalStateException("nobody handles this");
  }
}
