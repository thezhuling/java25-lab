package lab.gatherers;

import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Compiles a snippet, so "does not compile" can be a result instead of a broken build. */
class Javac {
  static String compile(String source, String... options) {
    var file =
        new SimpleJavaFileObject(URI.create("mem:///Snippet.java"), JavaFileObject.Kind.SOURCE) {
          @Override
          public CharSequence getCharContent(boolean ignore) {
            return source;
          }
        };
    var found = new DiagnosticCollector<JavaFileObject>();
    try {
      var task =
          ToolProvider.getSystemJavaCompiler()
              .getTask(null, null, found, List.of(options), null, List.of(file));
      ((JavacTask) task).analyze(); // all checks, but writes no class files
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return found.getDiagnostics().stream()
        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
        .findFirst()
        .map(d ->
            "does not compile: "
                + d.getMessage(Locale.ENGLISH)
                    .lines()
                    .map(String::strip)
                    .reduce((a, b) -> a + " " + b)
                    .orElse(""))
        .orElse("compiles");
  }
}
