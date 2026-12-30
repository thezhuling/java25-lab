package lab.fares;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
public class FareApi {
  private static final LocalDateTime DEPARTURE = LocalDateTime.of(2027, 3, 1, 8, 30);
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.US);

  @GetMapping("/fares")
  public Fare cheapest(@RequestParam String from, @RequestParam String to) {
    return new Fare(from + to + "101", TIME.format(DEPARTURE), new BigDecimal("880.50"));
  }

  @GetMapping("/fares/{id}")
  public Map<String, String> one(@PathVariable long id) {
    if (id > 100) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return Collections.singletonMap(
        "self", ServletUriComponentsBuilder.fromCurrentRequest().toUriString());
  }

  /** The signature of a departure, as an old partner wants it. */
  @GetMapping("/signature")
  public Map<String, String> signature() {
    return Collections.singletonMap("text", Signature.of(DEPARTURE.toLocalDate()));
  }
}
