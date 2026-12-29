package lab.gc.child;

import java.lang.management.ManagementFactory;

/** Prints what the JVM chose by itself. */
public class Which {
  public static void main(String[] args) {
    var names = new StringBuilder();
    for (var bean : ManagementFactory.getGarbageCollectorMXBeans())
      names.append(names.length() == 0 ? "" : ", ").append(bean.getName());
    System.out.println(
        "R processors "
            + Runtime.getRuntime().availableProcessors()
            + ", max heap "
            + (Runtime.getRuntime().maxMemory() >> 20)
            + " MB, beans: "
            + names);
  }
}
