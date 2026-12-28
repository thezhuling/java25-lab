package lab.autoconfig;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What a child adds to App when asked to. Not nested in App: nested configuration classes are picked up without asking. */
public class Extra {
    @Configuration
    public static class NeedsFlyway {
        NeedsFlyway(Flyway flyway) { }
    }

    @Configuration
    public static class NeedsClock {
        NeedsClock(Clock clock) { }
    }

    @Configuration
    public static class NeedsHikari {
        NeedsHikari(HikariDataSource dataSource) { }
    }

    @Configuration
    public static class OwnDataSource {
        @Bean
        HikariDataSource dataSource() {
            var own = new HikariDataSource();
            own.setJdbcUrl("jdbc:h2:mem:own");
            return own;
        }
    }

    @Configuration
    public static class OwnExcludeCheck {
        @Bean
        Map<String, String> excludeCheck() {
            return Map.of();
        }
    }
}
