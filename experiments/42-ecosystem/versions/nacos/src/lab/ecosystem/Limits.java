package lab.ecosystem;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.ScopedProxyMode;

/** The same key, bound in every way that comes up. */
class Limits {
  /** What a consumer of an interface-proxied record injects. */
  public interface Limit {
    int limit();
  }

  public static class PlainValue {
    @Value("${lab.limit}")
    int limit;
  }

  @RefreshScope
  public static class RefreshedValue {
    @Value("${lab.limit}")
    int limit;

    public int limit() {
      return limit;
    }
  }

  @ConfigurationProperties("lab")
  public static class Mutable {
    private int limit;

    public int getLimit() {
      return limit;
    }

    public void setLimit(int limit) {
      this.limit = limit;
    }
  }

  @ConfigurationProperties("lab")
  public record Plain(int limit) {}

  /** Immutable, but neither the class nor the accessor is final. */
  @RefreshScope
  @ConfigurationProperties("lab")
  public static class Immutable {
    private final int limit;

    public Immutable(int limit) {
      this.limit = limit;
    }

    public int limit() {
      return limit;
    }
  }

  @RefreshScope(proxyMode = ScopedProxyMode.INTERFACES)
  @ConfigurationProperties("lab")
  public record BehindInterface(int limit) implements Limit {}

  /** No proxy: whoever wants the current one has to ask the container every time. */
  @RefreshScope(proxyMode = ScopedProxyMode.NO)
  @ConfigurationProperties("lab")
  public record AskEveryTime(int limit) {}

  @RefreshScope
  @ConfigurationProperties("lab")
  public record DefaultProxy(int limit) {}
}
