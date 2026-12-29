package lab.orm.model;

import java.math.BigDecimal;

public record RouteRank(
    String origin,
    String destination,
    String carrier,
    long offers,
    BigDecimal lowest,
    BigDecimal average,
    long place) {}
