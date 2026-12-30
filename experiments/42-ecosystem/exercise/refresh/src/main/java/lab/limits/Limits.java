package lab.limits;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Both values are published together, so a reader must never see one old and one new. */
@Validated
@ConfigurationProperties("limits")
public record Limits(@Min(1) int maxOffers, int version) {}
