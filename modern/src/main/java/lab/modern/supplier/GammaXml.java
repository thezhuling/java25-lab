package lab.modern.supplier;

import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;
import lab.modern.model.Offer;

/** SOAP by hand with jakarta JAXB. */
class GammaXml {
    /** What the supplier speaks; the platform default (UTF-8 since JDK 18) must not matter. */
    private static final Charset GB18030 = Charset.forName("GB18030");
    private static final String SOAP = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String NS = "urn:gamma";
    private static final JAXBContext CONTEXT;

    static {
        try {
            CONTEXT = JAXBContext.newInstance(Envelope.class);
        } catch (JAXBException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static byte[] request(String from, String to, String date) {
        String xml = "<soap:Envelope xmlns:soap=\"" + SOAP + "\"><soap:Body><search xmlns=\"" + NS + "\">"
                + "<agency>演示旅行社</agency><from>" + from + "</from><to>" + to + "</to><date>" + date + "</date>"
                + "</search></soap:Body></soap:Envelope>";
        return xml.getBytes(GB18030);
    }

    static List<Offer> parse(byte[] body) throws JAXBException {
        Envelope e = (Envelope) CONTEXT.createUnmarshaller().unmarshal(new StringReader(new String(body, GB18030)));
        List<Offer> offers = new ArrayList<>();
        for (Fare f : e.body.response.fares) {
            Offer o = new Offer();
            o.setFlightNo(f.flightNo);
            o.setCarrier(f.carrier);
            o.setCabin(f.cabin);
            o.setPrice(f.price);
            o.setCurrency(f.currency);
            o.setBaggage(f.baggage);
            o.setDepartAt(LocalDateTime.parse(f.departAt));
            o.setValidUntil(f.validUntil);
            offers.add(o);
        }
        return offers;
    }

    @XmlRootElement(name = "Envelope", namespace = SOAP)
    @XmlAccessorType(XmlAccessType.FIELD)
    static class Envelope {
        @XmlElement(name = "Body", namespace = SOAP)
        Body body;
    }

    @XmlAccessorType(XmlAccessType.FIELD)
    static class Body {
        @XmlElement(name = "searchResponse", namespace = NS)
        Response response;
    }

    @XmlAccessorType(XmlAccessType.FIELD)
    static class Response {
        @XmlElement(name = "fare", namespace = NS)
        List<Fare> fares = new ArrayList<>();
    }

    @XmlAccessorType(XmlAccessType.FIELD)
    static class Fare {
        @XmlElement(namespace = NS) String flightNo;
        @XmlElement(namespace = NS) String carrier;
        @XmlElement(namespace = NS) String cabin;
        @XmlElement(namespace = NS) BigDecimal price;
        @XmlElement(namespace = NS) String currency;
        @XmlElement(namespace = NS) String baggage;
        @XmlElement(namespace = NS) String departAt;
        @XmlElement(namespace = NS) Date validUntil;
    }
}
