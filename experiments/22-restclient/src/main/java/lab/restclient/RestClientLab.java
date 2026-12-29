package lab.restclient;

/**
 * Lesson 22: which part of a call each timeout covers, what InetAddressFilter stops, and what
 * happens with a 4xx.
 */
public class RestClientLab {
  public static void main(String[] args) throws Exception {
    System.setProperty("sun.net.httpserver.nodelay", "true");
    String check = System.getenv("LAB_CHECK");
    if (check != null) {
      ModernCheck.run(java.nio.file.Path.of(check));
      return;
    }
    String part = System.getenv().getOrDefault("LAB_PART", "123");
    System.out.println(
        "Java "
            + Runtime.version()
            + ", Spring Boot "
            + org.springframework.boot.SpringBootVersion.getVersion());
    if (part.contains("1")) {
      System.out.println("\n-- 1 timeouts");
      Timeouts.run(System.getenv("LAB_SMALL") != null);
    }
    if (part.contains("2")) {
      System.out.println("\n-- 2 requests to internal addresses");
      Ssrf.run();
    }
    if (part.contains("3")) {
      System.out.println("\n-- 3 errors and interceptors");
      Errors.run();
    }
    System.exit(0);
  }
}
