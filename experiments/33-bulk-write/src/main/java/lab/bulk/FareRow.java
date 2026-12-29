package lab.bulk;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.BeanUtils;

@Entity
@Table(name = "fare_saveall")
@Getter
@Setter
class FareRow {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private String origin;
  private String destination;
  private String carrier;

  @Column(name = "flight_no")
  private String flightNo;

  private BigDecimal price;
  private String currency;
  private String baggage;

  @Column(name = "depart_at")
  private LocalDateTime departAt;

  @Column(name = "created_at")
  private LocalDateTime createdAt;

  static FareRow of(Fare fare) {
    var row = new FareRow();
    BeanUtils.copyProperties(fare, row);
    return row;
  }
}
