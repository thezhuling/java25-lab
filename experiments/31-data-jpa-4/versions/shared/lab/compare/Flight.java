package lab.compare;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
public class Flight {
  @Id Long id;
  String flightNo;
  String carrier;
  String origin;
  String destination;
  LocalDate departDate;
  BigDecimal price;

  @Override
  public String toString() {
    return id
        + " "
        + flightNo
        + " "
        + carrier
        + " "
        + origin
        + destination
        + " "
        + departDate
        + " "
        + price;
  }
}
