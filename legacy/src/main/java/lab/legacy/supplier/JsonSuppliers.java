package lab.legacy.supplier;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import lab.legacy.model.Offer;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/** Feign interfaces and the wire formats they return. */
public interface JsonSuppliers {

    @FeignClient(name = "alpha", url = "${supplier.url}")
    interface Alpha {
        @GetMapping("/alpha/search")
        AlphaBody search(@RequestParam("from") String from, @RequestParam("to") String to, @RequestParam("date") String date);
    }

    @FeignClient(name = "beta", url = "${supplier.url}")
    interface Beta {
        @GetMapping("/beta/search")
        BetaBody search(@RequestParam("from") String from, @RequestParam("to") String to, @RequestParam("date") String date);
    }

    @FeignClient(name = "gamma", url = "${supplier.url}")
    interface Gamma {
        @PostMapping(value = "/gamma/soap", consumes = "application/octet-stream")
        byte[] call(@RequestBody byte[] envelope);
    }

    @Data
    class AlphaBody {
        private List<Offer> offers;
    }

    @Data
    class BetaBody {
        private List<BetaItem> items;
    }

    @Data
    class BetaItem {
        private String flight;
        private String airline;
        @JsonProperty("class")
        private String cabin;
        private long amountCents;
        private String currency;
        private String baggage;
        private LocalDateTime departure;
        private Date expires;

        Offer toOffer() {
            Offer o = new Offer();
            o.setFlightNo(flight);
            o.setCarrier(airline);
            o.setCabin(cabin);
            o.setPrice(BigDecimal.valueOf(amountCents, 2));
            o.setCurrency(currency);
            o.setBaggage(baggage);
            o.setDepartAt(departure);
            o.setValidUntil(expires);
            return o;
        }
    }
}
