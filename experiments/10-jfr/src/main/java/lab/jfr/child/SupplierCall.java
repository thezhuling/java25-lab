package lab.jfr.child;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** A business event of our own. Works the same on JDK 11. */
@Name("lab.SupplierCall")
@Label("Supplier Call")
@Category("Lab")
@StackTrace(false)
public class SupplierCall extends Event {
  @Label("Supplier")
  public String supplier;

  @Label("Offers")
  public int offers;
}
