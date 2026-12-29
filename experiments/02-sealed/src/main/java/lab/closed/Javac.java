package lab.closed;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * Compiles source text into its own directory, so "does not compile" can be a result instead of a
 * broken build.
 */
class Javac {
  private static final Pattern PACKAGE = Pattern.compile("package ([\\w.]+);");
  private static final Pattern TYPE =
      Pattern.compile("public [\\w ]*?(?:class|interface|enum|record) (\\w+)");
  private final Path out;

  Javac() {
    try {
      out = Files.createTempDirectory("lesson-02-");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Empty when it compiled. Classes from earlier calls are on the class path, but are not compiled
   * again.
   */
  List<String> compile(String... sources) {
    return compile(List.of(), sources);
  }

  List<String> compile(List<String> extra, String... sources) {
    var options =
        new ArrayList<>(List.of("-d", out.toString(), "-cp", out.toString(), "-proc:none"));
    options.addAll(extra);
    var files = new ArrayList<JavaFileObject>();
    for (var s : sources) files.add(new Source(s));
    var found = new DiagnosticCollector<JavaFileObject>();
    ToolProvider.getSystemJavaCompiler().getTask(null, null, found, options, null, files).call();
    return found.getDiagnostics().stream()
        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
        .map(d ->
            d.getMessage(Locale.ENGLISH)
                    .lines()
                    .map(String::strip)
                    .reduce((a, b) -> a + " " + b)
                    .orElse("")
                + "  ["
                + Path.of(d.getSource().getName()).getFileName()
                + ":"
                + d.getLineNumber()
                + "]")
        .toList();
  }

  /** A fresh class loader each time, because class files may have been replaced. */
  ClassLoader load() {
    try {
      return new URLClassLoader(new URL[] {out.toUri().toURL()}, null);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static class Source extends SimpleJavaFileObject {
    private final String text;

    Source(String text) {
      super(
          URI.create(
              "mem:///" + find(PACKAGE, text).replace('.', '/') + "/" + find(TYPE, text) + ".java"),
          Kind.SOURCE);
      this.text = text;
    }

    @Override
    public CharSequence getCharContent(boolean ignore) {
      return text;
    }

    private static String find(Pattern p, String text) {
      var m = p.matcher(text);
      if (!m.find()) throw new IllegalArgumentException("no " + p + " in\n" + text);
      return m.group(1);
    }
  }
}
