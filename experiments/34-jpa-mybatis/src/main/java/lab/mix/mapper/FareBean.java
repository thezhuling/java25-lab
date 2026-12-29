package lab.mix.mapper;

import java.math.BigDecimal;
import lombok.Data;

/** The old way: the result is an object with setters. */
@Data
public class FareBean {
  private long id;
  private BigDecimal price;
  private String note;
}
