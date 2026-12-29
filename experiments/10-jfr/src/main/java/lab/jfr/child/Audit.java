package lab.jfr.child;

/** The annotation is on the class, not on the methods. */
@Timed
public class Audit {
  public int write(int id) {
    return Shop.spin(id, 100_000);
  }

  public int flush(int id) {
    return Shop.spin(id, 100_000);
  }
}
