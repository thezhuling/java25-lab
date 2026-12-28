package lab.jfr.child;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** An ordinary annotation. JFR knows nothing about it, a filter only names it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Timed {}
