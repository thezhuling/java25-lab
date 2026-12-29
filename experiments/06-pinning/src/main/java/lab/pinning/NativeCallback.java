package lab.pinning;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Java calls qsort of the C library, qsort calls back into Java, and the comparator sleeps. */
public class NativeCallback implements Runnable {
  private final int blockMs;
  private final MethodHandle qsort;

  public NativeCallback(int blockMs) {
    this.blockMs = blockMs;
    var linker = Linker.nativeLinker();
    qsort =
        linker.downcallHandle(
            linker.defaultLookup().find("qsort").orElseThrow(),
            FunctionDescriptor.ofVoid(
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_LONG,
                ValueLayout.ADDRESS));
  }

  int compare(MemorySegment a, MemorySegment b) {
    try {
      Thread.sleep(blockMs);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    return 0;
  }

  @Override
  public void run() {
    try (var arena = Arena.ofConfined()) {
      var compare =
          MethodHandles.lookup()
              .bind(
                  this,
                  "compare",
                  MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class));
      var callback =
          Linker.nativeLinker()
              .upcallStub(
                  compare,
                  FunctionDescriptor.of(
                      ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
                  arena);
      qsort.invokeExact(
          arena.allocateFrom(ValueLayout.JAVA_INT, 2, 1),
          2L,
          4L,
          callback); // two elements, one comparison
    } catch (Throwable t) {
      throw new IllegalStateException(t);
    }
  }
}
