package lab.modern;

import java.util.Collections;
import java.util.Map;
import lab.modern.model.Quote;
import lab.modern.model.QuoteQuery;
import lab.modern.store.QuoteStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/quotes")
@RequiredArgsConstructor
public class QuoteApi {
    private final QuoteAggregator aggregator;
    private final QuoteStore store;

    @PostMapping
    public Quote search(@RequestBody QuoteQuery query) {
        return aggregator.search(query);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Object> find(@PathVariable long id) {
        Quote quote = store.find(id);
        return quote == null
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(Collections.singletonMap("error", "NOT_FOUND"))
                : ResponseEntity.ok(quote);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> unreadable() {
        return Collections.singletonMap("error", "BAD_REQUEST");
    }
}
