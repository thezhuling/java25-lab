package lab.legacy;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableFeignClients
public class LegacyApp {
  public static void main(String[] args) {
    SpringApplication.run(LegacyApp.class, args);
  }

  @Bean(destroyMethod = "shutdown")
  ExecutorService supplierPool(@Value("${supplier.threads}") int threads) {
    return new ThreadPoolExecutor(
        threads,
        threads,
        60,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(10_000),
        new ThreadPoolExecutor.CallerRunsPolicy());
  }
}
