package lab.ecosystem;

import static lab.ecosystem.Report.*;

import com.alibaba.csp.sentinel.SphU;
import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.SentinelWebInterceptor;
import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.config.SentinelWebMvcConfig;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** sentinel-core and its adapter for Spring MVC 6, registered by hand on Spring MVC 7. */
@SpringBootApplication
@RestController
public class SentinelCore implements WebMvcConfigurer {
  public static void main(String[] args) {
    FlowRuleManager.loadRules(
        List.of(rule("code", 5), rule("/limited/{id}", 0), rule("GET:/unused", 0)));
    if (args[0].equals("core")) {
      core();
      System.exit(0);
    }
    try (var context = SpringApplication.run(SentinelCore.class, "--server.port=0")) {
      var port = context.getEnvironment().getProperty("local.server.port");
      need(
          "P9",
          "the 6.x adapter on Spring MVC 7, rule with count 0 on /limited/{id}",
          () -> get(port, "/limited/7"),
          x -> x.toString().startsWith("429"));
      control("P9", "/open/{id} has no rule", () -> get(port, "/open/7"), x -> x.equals("200 7"));
    }
    System.exit(0);
  }

  private static void core() {
    need("P9", "SphU.entry, 5 per second, 50 calls at once", SentinelCore::burst, few());
    control(
        "P9", "a resource without a rule, 50 calls", () -> passed("free", 50), x -> x.equals(50));
  }

  private static java.util.function.Predicate<Object> few() {
    // the window may turn over once in between, so up to twice the limit
    return x -> (int) x >= 5 && (int) x <= 10;
  }

  private static Object burst() {
    return passed("code", 50);
  }

  private static int passed(String resource, int calls) {
    int passed = 0;
    for (int i = 0; i < calls; i++)
      try (var entry = SphU.entry(resource)) {
        passed++;
      } catch (BlockException e) {
        // blocked is what the test counts
      }
    return passed;
  }

  static FlowRule rule(String resource, double count) {
    var rule = new FlowRule(resource);
    rule.setGrade(RuleConstant.FLOW_GRADE_QPS);
    rule.setCount(count);
    return rule;
  }

  static String get(String port, String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
      var response = client.send(request, BodyHandlers.ofString());
      return response.statusCode() + " " + response.body();
    }
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(new SentinelWebInterceptor(new SentinelWebMvcConfig()))
        .addPathPatterns("/**");
  }

  @GetMapping("/limited/{id}")
  String limited(@PathVariable String id) {
    return id;
  }

  @GetMapping("/open/{id}")
  String open(@PathVariable String id) {
    return id;
  }
}
