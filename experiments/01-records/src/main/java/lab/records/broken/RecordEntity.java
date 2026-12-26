package lab.records.broken;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** Not valid JPA. Kept out of the application's entity scan and tried on its own. */
@Entity
public record RecordEntity(@Id Long id, String name) {}
