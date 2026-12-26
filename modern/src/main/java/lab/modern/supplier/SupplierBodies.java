package lab.modern.supplier;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import lab.modern.model.Offer;
import lombok.Data;

/** Wire formats of the two JSON suppliers. */
interface SupplierBodies {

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
