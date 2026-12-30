package lab.fares;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/** Joins all fields of any object, private ones too. */
class Signature {
  static String of(Object o) {
    StringBuilder text = new StringBuilder(o.getClass().getSimpleName());
    for (Field f : o.getClass().getDeclaredFields()) {
      if (Modifier.isStatic(f.getModifiers())) continue;
      try {
        f.setAccessible(true);
        text.append('|').append(f.getName()).append('=').append(f.get(o));
      } catch (IllegalAccessException e) {
        throw new IllegalStateException(e);
      }
    }
    return text.toString();
  }
}
