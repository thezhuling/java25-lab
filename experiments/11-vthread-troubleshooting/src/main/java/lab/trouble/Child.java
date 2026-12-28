package lab.trouble;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** One JVM with one fault, and the tools of the same JDK to look at it from outside. */
class Child implements AutoCloseable {
    static final Path JAR = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
    static Path dir;
    static int files;

    final Path jdk;
    final Process process;
    private final BufferedReader in;
    private final BufferedWriter out;

    Child(Path jdk, List<String> options, String... args) throws Exception {
        this.jdk = jdk;
        var command = new ArrayList<>(List.of(jdk.resolve("bin/java").toString()));
        command.addAll(options);
        command.addAll(List.of("-cp", JAR.toString(), "lab.trouble.child.Faults"));
        command.addAll(List.of(args));
        process = new ProcessBuilder(command).redirectError(dir.resolve("err-" + files++ + ".txt").toFile()).start();
        in = process.inputReader();
        out = process.outputWriter();
        for (String l; !"ready".equals(l = in.readLine()); ) if (l == null) throw new IllegalStateException("no ready from " + command);
    }

    String ask(char question) throws Exception {
        out.write(question);
        out.flush();
        return in.readLine();
    }

    /** Our own printing uses the short name of the command, the temporary directory is left out. */
    List<String> jcmd(String... args) throws Exception {
        return exec(Stream.concat(Stream.of(jdk.resolve("bin/jcmd").toString(), String.valueOf(process.pid())), Stream.of(args)).toList());
    }

    List<String> jstack() throws Exception { return exec(List.of(jdk.resolve("bin/jstack").toString(), "-l", String.valueOf(process.pid()))); }

    Dump dump() throws Exception { return Dump.parse(dumpFile("json")); }

    String dumpFile(String format) throws Exception {
        var file = dir.resolve("dump-" + files++ + "." + format);
        jcmd("Thread.dump_to_file", "-format=" + format, file.toString());
        return Files.readString(file);
    }

    static List<String> exec(List<String> command) throws Exception {
        var out = dir.resolve("out-" + files++ + ".txt");
        var p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly().waitFor();
            throw new IllegalStateException("killed after 30 s: " + command);
        }
        return Files.readAllLines(out);
    }

    @Override public void close() throws Exception { process.destroyForcibly().waitFor(); }
}
