package lab.migrate;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The arguments every client gets. */
class Samples {
    static final String ODD = "a b+c&d=e/f%2F中";
    static final String TEXT = "{\"name\":\"测试\"}";
    static final String JSON_HEADER = "{\"a\":1}";

    static Map<String, String> headers() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Content-Type", "application/json;charset=UTF-8");
        m.put("X-Sign", "a,b:c==");
        m.put("X-Json", JSON_HEADER);
        m.put("X-Braces", "{token}");
        return m;
    }

    static Map<String, Object> parameters() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("a", "1 2");
        m.put("none", null);
        m.put("ids", List.of("x", "y"));
        return m;
    }

    static String big() { return "{\"name\":\"" + "x".repeat(5000) + "\"}"; }

    /** Not in alphabetical order, on purpose. */
    public static class Item {
        public int id = 1;
        public String code = "C";
        public String amount;
    }

    static byte[] soap() {
        return ("<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body><search xmlns=\"urn:gamma\">"
                + "<agency>演示旅行社</agency><from>HKG</from><to>TPE</to><date>2027-03-01</date></search></soap:Body></soap:Envelope>").getBytes(Charset.forName("GB18030"));
    }

    static String chain(Throwable e) {
        List<String> names = new ArrayList<>();
        for (Throwable t = e; t != null && names.size() < 5; t = t.getCause()) names.add(name(t.getClass()));
        Throwable said = e;
        while (said.getCause() != null && String.valueOf(said.getMessage()).startsWith("No fallback available")) said = said.getCause();
        String message = String.valueOf(said.getMessage()).split("\n")[0];
        return String.join(" <- ", names) + ": " + (message.length() > 110 ? message.substring(0, 110) + "..." : message);
    }

    static String name(Class<?> type) { return type.getName().substring(type.getName().lastIndexOf('.') + 1).replace('$', '.'); }

    private Samples() {}
}
