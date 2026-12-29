package lab.mix.mapper;

import java.io.Serializable;
import java.math.BigDecimal;

public record FareLine(long id, BigDecimal price, String note) implements Serializable {}
