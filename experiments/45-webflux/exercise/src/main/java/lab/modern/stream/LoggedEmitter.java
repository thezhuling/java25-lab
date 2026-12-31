package lab.modern.stream;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/// An SseEmitter that prints every attempt to send, also one that never reaches the network:
///
/// ```
/// SEND [stream] [ms since 1970] [heartbeat, or the name of the event] [ok, or failed and why]
/// ```
///
/// Part of the exercise check, please return this one and leave it as it is.
public class LoggedEmitter extends SseEmitter {
  private static final AtomicInteger STREAMS = new AtomicInteger();
  private static final Pattern NAME = Pattern.compile("(?m)^event:(.*)$");
  private final int stream = STREAMS.incrementAndGet();

  public LoggedEmitter(long timeoutMs) {
    super(timeoutMs);
  }

  @Override
  public void send(Object object, MediaType mediaType) throws IOException {
    send(event().data(object, mediaType));
  }

  @Override
  public void send(SseEventBuilder builder) throws IOException {
    send(builder.build());
  }

  @Override
  public void send(Set<DataWithMediaType> items) throws IOException {
    writeLock.lock(); // the same lock send takes, so the lines are in the order of the attempts
    try {
      super.send(items);
      log(items, "ok");
    } catch (IOException | RuntimeException e) {
      log(items, "failed " + e.getClass().getSimpleName());
      throw e;
    } finally {
      writeLock.unlock();
    }
  }

  private void log(Set<DataWithMediaType> items, String result) {
    var text =
        items.stream()
            .map(DataWithMediaType::getData)
            .filter(String.class::isInstance)
            .map(Object::toString)
            .collect(Collectors.joining());
    var name = NAME.matcher(text);
    var kind = name.find() ? name.group(1).strip() : text.startsWith(":") ? "heartbeat" : "data";
    System.out.println(
        "SEND " + stream + " " + System.currentTimeMillis() + " " + kind + " " + result);
  }
}
