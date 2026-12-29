package lab.httpservice;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Every interface of this lesson. None of them has an implementation. */
interface Clients {
    record AlphaOffer(String flightNo, String carrier) {}
    record AlphaBody(List<AlphaOffer> offers) {}
    record BetaItem(String flight, String airline, long amountCents) {}
    record BetaBody(List<BetaItem> items) {}

    @HttpExchange("/alpha")
    interface Alpha {
        @GetExchange("/search")
        AlphaBody search(@RequestParam String from, @RequestParam String to, @RequestParam String date);
    }

    @HttpExchange("/beta")
    interface Beta {
        @GetExchange("/search")
        BetaBody search(@RequestParam String from, @RequestParam String to, @RequestParam String date);
    }

    @HttpExchange("/gamma")
    interface Gamma {
        @PostExchange(url = "/soap", contentType = "application/octet-stream")
        byte[] bytes(@RequestBody byte[] envelope);

        @PostExchange(url = "/soap", contentType = "text/xml;charset=GB18030")
        String text(@RequestBody String envelope);

        @PostExchange(url = "/soap", contentType = "application/octet-stream")
        Envelope object(@RequestBody byte[] envelope);
    }

    @XmlRootElement(name = "Envelope", namespace = "urn:gamma")
    @XmlAccessorType(XmlAccessType.FIELD)
    class Envelope {
        @XmlElement(name = "fare", namespace = "urn:gamma") List<Fare> fares;
    }

    @XmlAccessorType(XmlAccessType.FIELD)
    class Fare {
        @XmlElement(namespace = "urn:gamma") String flightNo;
        @XmlElement(namespace = "urn:gamma") String carrier;
    }

    /** Says where a call arrived and with which header. */
    interface Probe {
        @GetExchange("/probe") String where();
        @HttpExchange(method = "GET", url = "/probe", headers = "X-From=annotation") String whereWithHeader();
        @GetExchange("/slow") String slow();
        default String twice() { return where() + " and " + where(); }
    }

    /** The address in the annotation, only the timeout is left to the group. */
    @HttpExchange("${peer.url}")
    interface Fixed {
        @GetExchange("/slow") String slow();
    }

    interface Results {
        @GetExchange("/status/{code}") AlphaOffer body(@PathVariable int code);
        @GetExchange("/status/{code}") ResponseEntity<AlphaOffer> entity(@PathVariable int code);
        @GetExchange("/status/{code}") Optional<AlphaOffer> optional(@PathVariable int code);
        @GetExchange("/status/{code}") HttpHeaders headers(@PathVariable int code);
    }

    interface Arguments {
        @GetExchange("/q") String plain(@RequestParam String from);
        @GetExchange("/q") String notRequired(@RequestParam(required = false) String from);
        @GetExchange("/q") String nullable(@RequestParam @Nullable String from);
        @GetExchange("/q/{id}") String path(@PathVariable String id);
        @PostExchange("/q") String body(@RequestBody AlphaOffer body);
    }

    interface TwoAnnotations {
        @GetExchange("/a") @PostExchange("/b") String call();
    }

    interface Forgotten {
        @GetExchange("/q") String parameter(String from);
        String method();
    }

    /** One method for all, the children say where and what. */
    interface Search<T> {
        @GetExchange("/search")
        T search(@RequestParam String from);
    }
    @HttpExchange("/alpha") interface AlphaSearch extends Search<AlphaBody> {}
    @HttpExchange("/beta") interface BetaSearch extends Search<BetaBody> {}
}
