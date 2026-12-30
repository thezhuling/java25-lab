package lab.aot;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;

/** Like a monitoring agent: it sees the bytes of every class, although it changes nothing. */
public class Agent {
  public static void premain(String args, Instrumentation instrumentation) {
    instrumentation.addTransformer(new ClassFileTransformer() {});
  }
}
