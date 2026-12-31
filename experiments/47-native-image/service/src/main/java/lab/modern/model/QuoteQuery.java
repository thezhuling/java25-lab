package lab.modern.model;

import java.time.LocalDate;

public record QuoteQuery(String from, String to, LocalDate departDate, Integer adults) {
  public QuoteQuery {
    adults = adults == null || adults < 1 ? 1 : adults;
  }
}
