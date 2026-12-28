package lab.orm.model;

import java.time.LocalDate;
import java.util.Set;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.MappedCollection;
import org.springframework.data.relational.core.mapping.Table;

/** A Set, because a List would need one more column in quote_offer for Spring Data JDBC. @Table is only needed because Spring Data JPA is on the class path too. */
@Table
public record Quote(
        @Id
        Long id, String origin, String destination, LocalDate departDate, int adults,
        @MappedCollection(idColumn = "quote_id")
        Set<Offer> offers) {
}
