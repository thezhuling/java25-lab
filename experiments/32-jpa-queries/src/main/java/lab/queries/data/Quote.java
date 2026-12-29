package lab.queries.data;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Entity
public class Quote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String origin;
    private String destination;
    private LocalDate departDate;
    private String note;
    @OneToMany(mappedBy = "quote", cascade = CascadeType.PERSIST)
    private List<Offer> offers = new ArrayList<>();
    @OneToMany(mappedBy = "quote", cascade = CascadeType.PERSIST)
    private List<Remark> remarks = new ArrayList<>();
    @OneToMany(mappedBy = "quote", cascade = CascadeType.PERSIST)
    private Set<Tag> tags = new HashSet<>();

    protected Quote() { }

    /** Prices of quote n: n*100+10, n*100+20, n*100+30. */
    Quote(int n) {
        origin = n % 2 == 1 ? "HKG" : "SZX";
        destination = n <= 5 ? "SIN" : "BKK";
        departDate = LocalDate.of(2031, 7, n);
        for (int i = 1; i <= 3; i++) offers.add(new Offer(this, "CX" + n + i, BigDecimal.valueOf(n * 100 + i * 10)));
        for (int i = 1; i <= 2; i++) remarks.add(new Remark(this, "remark " + i));
        for (int i = 1; i <= 2; i++) tags.add(new Tag(this, "tag " + i));
    }

    public Long getId() { return id; }
    public String getOrigin() { return origin; }
    public String getDestination() { return destination; }
    public LocalDate getDepartDate() { return departDate; }
    public String getNote() { return note; }
    public List<Offer> getOffers() { return offers; }
    public List<Remark> getRemarks() { return remarks; }
    public Set<Tag> getTags() { return tags; }
}
