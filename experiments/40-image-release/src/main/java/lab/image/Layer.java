package lab.image;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;

/// One layer of an image, read from `docker save`.
///
/// `gzip` is the size after gzip with the default level of the JDK. A push sends gzip as well, but
/// from another implementation, so the real number differs a little.
record Layer(String id, long tar, long gzip, Map<String, File> files) {
  /** Time in seconds since 1970, and a checksum of the content. */
  record File(long size, long seconds, long crc) {}

  private static final Map<String, Layer> known = new LinkedHashMap<>();

  /** The layers of an image from bottom to top. */
  static List<Layer> of(String image) throws Exception {
    return of(image, (id, bytes) -> {});
  }

  /** The visitor sees the raw bytes of each layer. It is only asked about layers not seen yet. */
  static List<Layer> of(String image, BiConsumer<String, byte[]> visitor) throws Exception {
    var ids = Docker.layers(image);
    if (!known.keySet().containsAll(ids)) {
      var command = Docker.command(List.of("save", image));
      var save = new ProcessBuilder(command).start();
      Proc.all.add(save);
      try (var in = new BufferedInputStream(save.getInputStream(), 1 << 20)) {
        entries(
            in,
            (name, seconds, size, content) -> {
              var id = "sha256:" + name.substring(name.lastIndexOf('/') + 1);
              if (!ids.contains(id) || known.containsKey(id)) return;
              var bytes = content.readNBytes((int) size);
              visitor.accept(id, bytes);
              known.put(id, new Layer(id, size, gzip(bytes), files(bytes)));
            });
        in.transferTo(OutputStream.nullOutputStream()); // the padding, or docker complains
      }
      if (save.waitFor() != 0) throw new IllegalStateException("docker save failed");
      Proc.all.remove(save);
    }
    return ids.stream()
        .map(id -> {
          var layer = known.get(id);
          if (layer == null) throw new IllegalStateException("not in docker save: " + id);
          return layer;
        })
        .toList();
  }

  private static long gzip(byte[] bytes) throws IOException {
    var counter =
        new OutputStream() {
          long n;

          @Override
          public void write(int b) {
            n++;
          }

          @Override
          public void write(byte[] b, int off, int len) {
            n += len;
          }
        };
    try (var out = new GZIPOutputStream(counter, 1 << 16)) {
      out.write(bytes);
    }
    return counter.n;
  }

  private static Map<String, File> files(byte[] tar) throws IOException {
    var files = new TreeMap<String, File>();
    entries(
        new ByteArrayInputStream(tar),
        (name, seconds, size, content) -> {
          var crc = new CRC32();
          crc.update(content.readNBytes((int) size));
          files.put(name, new File(size, seconds, crc.getValue()));
        });
    return files;
  }

  interface Entry {
    void accept(String name, long seconds, long size, InputStream content) throws IOException;
  }

  /** A minimal reader for tar files: names, times, and the PAX headers for long names. */
  static void entries(InputStream in, Entry visitor) throws IOException {
    String longName = null;
    var pax = new TreeMap<String, String>();
    for (byte[] h; (h = in.readNBytes(512)).length == 512 && h[0] != 0; ) {
      long size = octal(h, 124, 12);
      long padding = (512 - size % 512) % 512;
      char type = (char) h[156];
      if (type == 'L') {
        longName = text(in.readNBytes((int) size), 0, (int) size);
      } else if (type == 'x' || type == 'g') {
        // the lengths in it count bytes, so one byte has to stay one character
        var content = new String(in.readNBytes((int) size), StandardCharsets.ISO_8859_1);
        for (int at = 0; type == 'x' && at < content.length(); ) {
          int space = content.indexOf(' ', at);
          int end = at + Integer.parseInt(content.substring(at, space));
          var pair = content.substring(space + 1, Math.min(end, content.length()) - 1);
          pax.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
          at = end;
        }
      } else {
        var name = text(h, 0, 100);
        var prefix = text(h, 345, 155);
        if (new String(h, 257, 6, StandardCharsets.ISO_8859_1).equals("ustar\0")
            && !prefix.isEmpty()) name = prefix + "/" + name;
        if (longName != null) name = longName;
        name = pax.getOrDefault("path", name);
        long seconds = octal(h, 136, 12);
        if (pax.containsKey("mtime"))
          seconds = (long) Math.floor(Double.parseDouble(pax.get("mtime")));
        var limited = new Limited(in, size);
        visitor.accept(name, seconds, size, limited);
        limited.transferTo(OutputStream.nullOutputStream());
        longName = null;
        pax.clear();
      }
      in.skipNBytes(padding);
    }
  }

  private static class Limited extends InputStream {
    private final InputStream in;
    private long left;

    Limited(InputStream in, long left) {
      this.in = in;
      this.left = left;
    }

    @Override
    public int read() throws IOException {
      if (left == 0) return -1;
      left--;
      return in.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (left == 0) return -1;
      int n = in.read(b, off, (int) Math.min(len, left));
      if (n > 0) left -= n;
      return n;
    }
  }

  private static String text(byte[] b, int from, int length) {
    int end = from;
    while (end < from + length && b[end] != 0) end++;
    return new String(b, from, end - from, StandardCharsets.UTF_8);
  }

  private static long octal(byte[] b, int from, int length) {
    if (b[from] < 0) { // base 256, for large values
      long n = b[from] & 0x3f;
      for (int i = from + 1; i < from + length; i++) n = n << 8 | b[i] & 0xff;
      return n;
    }
    var digits = text(b, from, length).strip();
    return digits.isEmpty() ? 0 : Long.parseLong(digits, 8);
  }
}
