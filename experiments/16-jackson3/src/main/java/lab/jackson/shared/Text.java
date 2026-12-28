package lab.jackson.shared;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.Iterator;
import java.util.Objects;

/** Prints results for the parent JVM and compares values without trusting any library. */
public class Text {
    public static final String MARK = "@@";

    public static void emit(String... fields) {
        StringBuilder line = new StringBuilder(MARK);
        for (String f : fields) line.append('\t').append(String.valueOf(f).replace("\t", " ").replace("\r", "").replace("\n", " "));
        System.out.println(line);
    }

    public static String error(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String message = String.valueOf(root.getMessage()).split("\n")[0];
        return root.getClass().getSimpleName() + ": " + (message.length() > 170 ? message.substring(0, 170) + "..." : message);
    }

    public static String describe(Object v) {
        if (v == null) return "null";
        if (v instanceof String) return '"' + (String) v + '"';
        if (v instanceof Enum) return ((Enum<?>) v).name();
        if (v.getClass().getName().startsWith("java")) return String.valueOf(v);
        StringBuilder s = new StringBuilder("{");
        for (Field f : v.getClass().getDeclaredFields())
            if (!Modifier.isStatic(f.getModifiers())) s.append(s.length() > 1 ? ", " : "").append(f.getName()).append('=').append(describe(get(f, v)));
        return s.append('}').toString();
    }

    /** null when equal, otherwise "type ..." or "value ..." for the first difference. Two lists of different classes count as equal. */
    public static String diff(String path, Object expected, Object actual) {
        if (expected == null || actual == null) return expected == actual ? null : "value " + path + ": " + describe(expected) + " became " + describe(actual);
        if (expected instanceof Collection && actual instanceof Collection) {
            Collection<?> e = (Collection<?>) expected, a = (Collection<?>) actual;
            if (e.size() != a.size()) return "value " + path + ": size " + e.size() + " became " + a.size();
            Iterator<?> i = a.iterator();
            int n = 0;
            for (Object x : e) {
                String d = diff(path + "[" + n++ + "]", x, i.next());
                if (d != null) return d;
            }
            return null;
        }
        if (expected.getClass() != actual.getClass()) return "type " + path + ": " + expected.getClass().getSimpleName() + " became " + actual.getClass().getSimpleName();
        if (expected.getClass().getName().startsWith("java") || expected instanceof Enum)
            return Objects.equals(expected, actual) ? null : "value " + path + ": " + describe(expected) + " became " + describe(actual);
        for (Field f : expected.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            String d = diff(path + "." + f.getName(), get(f, expected), get(f, actual));
            if (d != null) return d;
        }
        return null;
    }

    private static Object get(Field f, Object v) {
        try {
            f.setAccessible(true);
            return f.get(v);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(String text) {
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
