package lab.modern;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/// The start of the exercise: model and supplier are copies from modern, there is no database.
///
/// Still missing, and yours to write, is a controller for
///
/// ```
/// GET /quotes/stream?from=SLO&to=TPE&departDate=2027-03-01
/// ```
///
/// It returns a LoggedEmitter. The events are described in SupplierEvent and Done.
@SpringBootApplication
public class StreamApp {
  public static void main(String[] args) {
    SpringApplication.run(StreamApp.class, args);
  }
}
