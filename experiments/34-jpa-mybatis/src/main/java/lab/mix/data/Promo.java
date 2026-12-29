package lab.mix.data;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The program assigns the key. */
@Entity
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class Promo {
  @Id private String code;
  private int percent;
}
