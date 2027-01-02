package lab.http3.exercise;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient.Version;
import java.time.Duration;
import javax.net.ssl.SSLContext;

/// Exercise: a GET that prefers HTTP/3 and still works where UDP is blocked. Keep the signatures,
/// the check calls them. One caller is used for many requests.
///
/// - No connection over HTTP/3: send the request again over TCP. Only if it cannot have reached the
///   server.
/// - Remember that HTTP/3 failed for this host and port, and go straight to TCP for `retryAfter`.
///   Then try HTTP/3 again.
/// - `H3_ONLY` never uses TCP, it fails.
/// - `limit` is for the whole call, however many attempts it takes.
/// - Log the protocol that each call really used.
public class Http3Caller implements AutoCloseable {
  public enum Strategy {
    /// HTTP/3 set on the request
    REQUEST,
    /// HTTP/3 set on the client only
    CLIENT,
    /// HTTP/3 set on the request, but only once the server has announced it
    ALT_SVC,
    /// HTTP/3 or nothing
    H3_ONLY
  }

  /// `fellBack`: your code chose TCP, because HTTP/3 failed now or a short while ago. It stays
  /// false when the JDK chose HTTP/2 by itself.
  public record Answer(int status, Version version, boolean fellBack) {}

  public Http3Caller(SSLContext tls, Duration limit, Duration retryAfter) {}

  public Answer call(URI uri, Strategy strategy) throws IOException, InterruptedException {
    throw new UnsupportedOperationException("not written yet");
  }

  @Override
  public void close() {}
}
