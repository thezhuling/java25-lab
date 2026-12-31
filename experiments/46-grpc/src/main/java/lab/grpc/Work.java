package lab.grpc;

import io.grpc.Context;
import io.grpc.stub.ServerCallStreamObserver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lab.alpha.v1.SearchReply;

/// Three seconds of work in a server method whose caller gives up earlier. Only the reaction
/// differs:
///
/// - `SLP`: none
/// - `POL`: looks at `isCancelled()` every 50 ms
/// - `CTX`: a listener on the `Context` interrupts the thread
/// - `HND`: `setOnCancelHandler` interrupts the thread
/// - `ASY`: like `HND`, but the work is on another thread and the server method has returned
class Work {
  private final String mode;
  private final ServerCallStreamObserver<SearchReply> out;
  private final CompletableFuture<Work> done;
  // Taken in the server method: a thread of its own would not have it.
  private final Context context = Context.current();
  private final long start = System.nanoTime();
  private Thread worker;
  private boolean working = true;

  volatile long stoppedMs;
  volatile long callbackMs = -1;
  volatile boolean interrupted;
  volatile boolean cancelled;
  volatile Throwable cause;

  Work(String mode, ServerCallStreamObserver<SearchReply> out, CompletableFuture<Work> done) {
    this.mode = mode;
    this.out = out;
    this.done = done;
  }

  void start() {
    if (mode.equals("HND") || mode.equals("ASY")) out.setOnCancelHandler(this::callback);
    if (mode.equals("ASY")) {
      // Hold the lock so that a callback cannot come before the field is set.
      synchronized (this) {
        worker = Thread.ofPlatform().name("own-worker").start(this::run);
      }
    } else {
      worker = Thread.currentThread();
      run();
    }
  }

  private void run() {
    Context.CancellationListener listener = c -> callback();
    // Also called when a call ends normally, so it has to be removed or it hits the next user of
    // this thread.
    if (mode.equals("CTX")) context.addListener(listener, Runnable::run);
    try {
      if (mode.equals("POL")) {
        while (ms() < 3000 && !out.isCancelled()) Thread.sleep(50);
      } else {
        Thread.sleep(3000);
      }
    } catch (InterruptedException e) {
      interrupted = true;
    } finally {
      context.removeListener(listener);
      synchronized (this) {
        working = false;
        Thread.interrupted();
      }
    }
    stoppedMs = ms();
    cancelled = out.isCancelled();
    cause = context.cancellationCause();
    // A caller without a deadline is still there and gets its answer after 3 s.
    if (!cancelled) AlphaService.answer(out, SearchReply.getDefaultInstance());
    // For HND the callback may still be waiting for this method to return.
    if (mode.equals("HND") && callbackMs < 0) return;
    done.complete(this);
  }

  private void callback() {
    callbackMs = ms();
    synchronized (this) {
      if (working) {
        worker.interrupt();
        return;
      }
    }
    if (mode.equals("HND")) done.complete(this);
  }

  private long ms() {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
  }

  @Override
  public String toString() {
    return "work ended at %d ms, interrupted=%s, isCancelled=%s, cause \"%s\"%s"
        .formatted(
            stoppedMs,
            interrupted,
            cancelled,
            cause == null ? "none" : cause.getMessage(),
            callbackMs < 0 ? "" : ", callback at %d ms".formatted(callbackMs));
  }
}
