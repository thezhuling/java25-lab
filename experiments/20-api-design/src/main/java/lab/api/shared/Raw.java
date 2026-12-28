package lab.api.shared;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** Plain HTTP over a socket. A real client would clean up the path before sending it, or refuse the method. */
public class Raw {
    public final int status;
    public final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    public final String body;

    private Raw(String response) {
        int end = response.indexOf("\r\n\r\n");
        String[] lines = response.substring(0, end).split("\r\n");
        status = Integer.parseInt(lines[0].split(" ")[1]);
        for (int i = 1; i < lines.length; i++) headers.merge(lines[i].split(": ?", 2)[0], lines[i].split(": ?", 2)[1], (a, b) -> a + ", " + b);
        String raw = response.substring(end + 4);
        if ("chunked".equals(headers.get("Transfer-Encoding"))) raw = unchunk(raw);
        body = new String(raw.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    /** extra: header lines such as "Accept: text/plain"; the last one may be a body, marked with "body: ". */
    public static Raw send(int port, String method, String path, String... extra) throws IOException {
        StringBuilder head = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n");
        String body = "";
        for (String line : extra) if (line.startsWith("body: ")) body = line.substring(6); else head.append(line).append("\r\n");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 0) head.append("Content-Length: ").append(bytes.length).append("\r\n");
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write((head + "\r\n").getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().write(bytes);
            InputStream in = socket.getInputStream();
            return new Raw(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1));
        }
    }

    public String type() { return headers.getOrDefault("Content-Type", "-"); }

    // works on bytes that were read as ISO-8859-1, because chunk sizes count bytes
    private static String unchunk(String s) {
        StringBuilder out = new StringBuilder();
        for (int at = 0; ; ) {
            int eol = s.indexOf("\r\n", at), n = Integer.parseInt(s.substring(at, eol).trim(), 16);
            if (n == 0) return out.toString();
            out.append(s, eol + 2, eol + 2 + n);
            at = eol + 4 + n;
        }
    }
}
