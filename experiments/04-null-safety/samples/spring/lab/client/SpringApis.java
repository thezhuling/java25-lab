package lab.client;

import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.web.client.RestClient;

public class SpringApis {
    static int body(RestClient http) {
        return http.get().uri("/empty").retrieve().body(String.class).length();
    }

    static int requiredBody(RestClient http) {
        return http.get().uri("/empty").retrieve().requiredBody(String.class).length();
    }

    static String option(ApplicationArguments args) {
        return args.getOptionValues("supplier").getFirst();
    }

    public static Map<String, Callable<Object>> calls(String url) {
        var http = RestClient.create(url);
        return new java.util.TreeMap<>(Map.of(
                "RestClient body(), empty response", () -> body(http),
                "RestClient requiredBody(), empty response", () -> requiredBody(http),
                "Boot getOptionValues(), option not given", () -> option(new DefaultApplicationArguments())));
    }
}
