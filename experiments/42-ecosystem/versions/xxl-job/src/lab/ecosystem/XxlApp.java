package lab.ecosystem;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.xxl.job.core.handler.annotation.XxlJob;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * An executor with four jobs. There is no starter for 3.5.0: the bean below is the official way.
 */
@SpringBootApplication
public class XxlApp {
  static final List<String> EVENTS = new CopyOnWriteArrayList<>();

  public static void main(String[] args) throws Exception {
    var context = SpringApplication.run(XxlApp.class, args);
    Commands.answer("READY");
    Commands.serve((command, argument) ->
        switch (command) {
          case "events" -> EVENTS;
          default -> throw new IllegalArgumentException(command);
        });
    context.close();
    System.exit(0);
  }

  @XxlJob("good")
  public void good() {
    XxlJobHelper.handleSuccess("ran in the executor on port " + System.getenv("EXECUTOR_PORT"));
  }

  @XxlJob("boom")
  public void boom() {
    throw new IllegalStateException("supplier list is empty");
  }

  /** Reacts to the interrupt that a timeout sends. */
  @XxlJob("polite")
  public void polite() {
    var start = System.nanoTime();
    try {
      Thread.sleep(8000);
      EVENTS.add("polite ran to the end");
    } catch (InterruptedException e) {
      EVENTS.add("polite interrupted after " + seconds(start) + " s");
    }
  }

  /** Swallows it, like a loop around a blocking call that logs and continues. */
  @XxlJob("stubborn")
  public void stubborn() {
    var start = System.nanoTime();
    while (System.nanoTime() - start < 6_000_000_000L)
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        EVENTS.add("stubborn interrupted after " + seconds(start) + " s");
      }
    EVENTS.add("stubborn ran to the end after " + seconds(start) + " s");
  }

  private static long seconds(long start) {
    return Math.round((System.nanoTime() - start) / 1e9);
  }

  @Bean
  XxlJobSpringExecutor executor() {
    var port = Integer.parseInt(System.getenv("EXECUTOR_PORT"));
    var x = new XxlJobSpringExecutor();
    x.setAdminAddresses(System.getenv("ADMIN"));
    x.setAccessToken(System.getenv("ACCESS_TOKEN"));
    x.setAppname("lesson42");
    // the admin runs in a container and calls back to the host
    x.setAddress("http://host.docker.internal:" + port);
    x.setPort(port);
    x.setLogPath(System.getProperty("user.home") + "/xxl-job");
    return x;
  }
}
