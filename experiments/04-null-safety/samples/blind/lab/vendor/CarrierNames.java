package lab.vendor;

/** Stands for a third-party library without any annotations. */
public class CarrierNames {
    public String of(String code) {
        return "XA".equals(code) ? "Example Air" : null;
    }
}
