package lab.smoke;

import com.alibaba.nacos.api.NacosFactory;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

/** Does Boot 4.2 start with these two, and does one round trip work? Anything deeper belongs to the ecosystem lesson. */
@SpringBootApplication
public class SmokeApp {
    private final Environment env;
    private final DiscoveryClient discovery;

    SmokeApp(Environment env, DiscoveryClient discovery) {
        this.env = env;
        this.discovery = discovery;
    }

    public static void main(String[] args) throws Exception {
        // Publish first, so the config import has something to read.
        var config = NacosFactory.createConfigService("127.0.0.1:18848");
        config.publishConfig("smoke.properties", "DEFAULT_GROUP", "lab.greeting=from-nacos", "properties");
        for (int i = 0; i < 50 && config.getConfig("smoke.properties", "DEFAULT_GROUP", 1000) == null; i++) Thread.sleep(100);
        config.shutDown();
        SpringApplication.run(SmokeApp.class, args);
    }

    @EventListener(ApplicationReadyEvent.class)
    void check() throws InterruptedException {
        report("nacos-config", "from-nacos".equals(env.getProperty("lab.greeting")), env.getProperty("lab.greeting"));
        for (int i = 0; i < 50 && discovery.getInstances("smoke").isEmpty(); i++) Thread.sleep(200);
        var found = discovery.getInstances("smoke");
        report("nacos-discovery", !found.isEmpty(), found.size() + " instance(s)");
    }

    private static void report(String what, boolean ok, String detail) {
        System.out.println("SMOKE " + (ok ? "PASS " : "FAIL ") + what + ": " + detail);
    }

    @XxlJob("smokeJob")
    public void job() {
        XxlJobHelper.handleSuccess("ran on " + Runtime.version());
    }

    @Bean
    XxlJobSpringExecutor xxlJobExecutor() {
        var x = new XxlJobSpringExecutor();
        x.setAdminAddresses("http://127.0.0.1:18080");
        x.setAccessToken("default_token");
        x.setAppname("xxl-job-executor-sample");
        // The admin runs in a container and calls back to the host.
        x.setAddress("http://host.docker.internal:19999");
        x.setPort(19999);
        x.setLogPath(System.getProperty("java.io.tmpdir") + "/java25-lab-xxl");
        return x;
    }
}
