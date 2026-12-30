package lab.fares;

import java.math.BigDecimal;

public class Fare {
  private final String flightNo;
  private final String departLabel;
  private final BigDecimal lowestPrice;

  Fare(String flightNo, String departLabel, BigDecimal lowestPrice) {
    this.flightNo = flightNo;
    this.departLabel = departLabel;
    this.lowestPrice = lowestPrice;
  }

  public String getFlightNo() {
    return flightNo;
  }

  public String getDepartLabel() {
    return departLabel;
  }

  public BigDecimal getLowestPrice() {
    return lowestPrice;
  }
}
