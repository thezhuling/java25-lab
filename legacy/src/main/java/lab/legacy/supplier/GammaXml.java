package lab.legacy.supplier;

import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import javax.xml.bind.JAXBContext;
import javax.xml.bind.JAXBException;
import javax.xml.bind.annotation.XmlAccessType;
import javax.xml.bind.annotation.XmlAccessorType;
import javax.xml.bind.annotation.XmlElement;
import javax.xml.bind.annotation.XmlRootElement;
import lab.legacy.model.Offer;

/** SOAP by hand with javax JAXB. */
class GammaXml {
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

    /**
     * Trap for the migration lesson: getBytes() and new String(byte[]) use the platform charset. The supplier speaks
     * GB18030, so this only works because the server is started with -Dfile.encoding=GB18030.
     */
    static byte[] request(String from, String to, String date) {
        String xml = "<soap:Envelope xmlns:soap=\"" + SOAP + "\"><soap:Body><search xmlns=\"" + NS + "\">"
                + "<agency>演示旅行社</agency><from>" + from + "</from><to>" + to + "</to><date>" + date + "</date>"
                + "</search></soap:Body></soap:Envelope>";
        return xml.getBytes();
    }

    static List<Offer> parse(byte[] body) throws JAXBException {
        Envelope e = (Envelope) CONTEXT.createUnmarshaller().unmarshal(new StringReader(new String(body)));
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
