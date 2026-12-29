package lab.mix.legacy;

import java.time.LocalDate;
import java.util.List;
import lombok.Data;

@Data
public class QuoteBean {
  private Long id;
  private String from;
  private String to;
  private LocalDate departDate;
  private int adults;
  private OfferBean cheapest;
  private List<OfferBean> offers;
}
