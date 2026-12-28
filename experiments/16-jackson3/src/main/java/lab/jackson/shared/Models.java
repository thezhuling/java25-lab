package lab.jackson.shared;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;

/** The same class files on both sides, so a difference can only come from the libraries. */
public class Models {
    public static class Order { public String zeta = "z"; public String alpha = "a"; public String middle; }

    /** The annotation moved nowhere, both versions read com.fasterxml.jackson.annotation. */
    @JsonPropertyOrder({"zeta", "alpha"})
    public static class Ordered { public String alpha = "a"; public String zeta = "z"; }

    /** Both constructors, what Lombok writes for @NoArgsConstructor plus @AllArgsConstructor. */
    public static class BothConstructors {
        public String zeta;
        public int count;
        public String alpha;
        public BothConstructors() { }
        public BothConstructors(String zeta, int count, String alpha) { this.zeta = zeta; this.count = count; this.alpha = alpha; }
    }

    public static class AllArgsOnly {
        private final String zeta;
        private final int count;
        public AllArgsOnly(String zeta, int count) { this.zeta = zeta; this.count = count; }
        public String getZeta() { return zeta; }
        public int getCount() { return count; }
    }

    public enum Plain { OPEN, SOLD_OUT }

    public enum WithToString {
        OPEN("open for sale");
        private final String label;
        WithToString(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public static class Empty { }

    public static class Numbers { public int n; public Integer boxed; }

    public static class Maybe { public Optional<String> filled = Optional.of("x"); public Optional<String> empty = Optional.empty(); }

    /** Accessors as Lombok names them. */
    public static class Phone implements Serializable {
        private static final long serialVersionUID = 1;
        private String iPhone;
        public String getIPhone() { return iPhone; }
        public void setIPhone(String v) { iPhone = v; }
    }

    /** The name written down on both accessors, so no version has to guess it. */
    public static class PhoneNamed {
        private String iPhone;
        @JsonProperty("iphone") public String getIPhone() { return iPhone; }
        @JsonProperty("iphone") @JsonAlias("iPhone") public void setIPhone(String v) { iPhone = v; }
    }

    public static class Price { public BigDecimal price = new BigDecimal("100.00"); }

    /** What JAXB generates for a list: no setter. */
    public static class GetterOnly {
        private final List<String> items = new ArrayList<>();
        public List<String> getItems() { return items; }
    }

    /** The annotation of databind did move. A Long as text is common for JavaScript clients. */
    public static class LongAsText { @JsonSerialize(using = ToStringSerializer.class) public long id = 9007199254740993L; }

    public static class SqlDateFormatted {
        @JsonFormat(pattern = "yyyy-MM-dd", timezone = "Asia/Shanghai") public java.sql.Date day = java.sql.Date.valueOf("2026-01-02");
    }

    /** A typical cached value, nothing special in it. */
    public static class Quote implements Serializable {
        private static final long serialVersionUID = 1;
        public long id;
        public String flightNo;
        public int seats;
        public BigDecimal price;
        public Date validUntil;
        public Plain status;
        public List<String> tags;
        public Phone none;

        public static Quote sample() {
            Quote q = new Quote();
            q.id = 7;
            q.flightNo = "XA488";
            q.seats = 3;
            q.price = new BigDecimal("1200.50");
            q.validUntil = new Date(1767323045000L);
            q.status = Plain.SOLD_OUT;
            q.tags = new ArrayList<>(List.of("b", "a"));
            return q;
        }
    }

    public static final class FinalMoney implements Serializable {
        private static final long serialVersionUID = 1;
        public BigDecimal amount = new BigDecimal("1200.50");
    }

    public static class EnumHolder implements Serializable {
        private static final long serialVersionUID = 1;
        public WithToString status;
    }

    public static class TimeHolder implements Serializable {
        private static final long serialVersionUID = 1;
        public LocalDateTime at;
    }

    public static class ListHolder implements Serializable {
        private static final long serialVersionUID = 1;
        public List<String> tags;
    }

    /** What the old service signs in the exercise: the Offer of the legacy project. */
    public static class Offer {
        public String supplier, flightNo, carrier, cabin;
        public BigDecimal price;
        public String currency, baggage;
        public LocalDateTime departAt;
        public Date validUntil;
    }
}
