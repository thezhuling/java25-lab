package lab.server;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A child JVM running this same jar. Commands go to its stdin, answers are the stdout lines "R key=value ...". */
class Proc implements AutoCloseable {
    static final Set<Process> all = ConcurrentHashMap.newKeySet();
    static { Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly))); }

    final Process process;
    final Map<String, String> hello;
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
    private final PrintStream in;

    Proc(List<String> jvm, String... args) throws Exception {
        var command = new ArrayList<String>();
        command.add(java());
        command.addAll(jvm);
        command.addAll(List.of("-jar", Path.of(System.getProperty("java.class.path")).toAbsolutePath().toString()));
        command.addAll(List.of(args));
        process = new ProcessBuilder(command).redirectErrorStream(true).start();
        all.add(process);
        in = new PrintStream(process.getOutputStream(), true);
        Thread.ofVirtual().start(() -> {
            try (var out = process.inputReader()) {
                for (String line; (line = out.readLine()) != null; ) if (line.startsWith("R ")) answers.add(line.substring(2)); else log.add(line);
            } catch (IOException e) { /* killed */ }
        });
        hello = answer(30);
        if (hello == null) throw new IllegalStateException(String.join(" ", args) + "\n" + String.join("\n", log));
    }

    static String java() { return Path.of(System.getProperty("java.home"), "bin/java").toString(); }

    /** Null if there is no answer in time. */
    Map<String, String> ask(String command, int seconds) throws InterruptedException {
        in.println(command);
        return answer(seconds);
    }

    Map<String, String> ask(String command) throws InterruptedException {
        var a = ask(command, 30);
        if (a == null) throw new IllegalStateException("no answer to " + command + "\n" + String.join("\n", log));
        return a;
    }

    private Map<String, String> answer(int seconds) throws InterruptedException {
        String line = null;
        for (int i = 0; i < seconds * 10 && line == null; i++) {
            line = answers.poll(100, TimeUnit.MILLISECONDS);
            if (line == null && !process.isAlive() && answers.isEmpty()) return null;
        }
        if (line == null) return null;
        var map = new HashMap<String, String>();
        for (var pair : line.split(" ")) map.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
        return map;
    }

    /** Physical memory as the operating system sees it, in MB. Pages that macOS has compressed or swapped out are missing. */
    static long rss(long pid) throws Exception {
        var p = new ProcessBuilder("ps", "-o", "rss=", "-p", "" + pid).start();
        var text = new String(p.getInputStream().readAllBytes()).strip();
        return text.isEmpty() ? 0 : Long.parseLong(text) / 1024;
    }

    long rss() throws Exception { return rss(process.pid()); }

    @Override
    public void close() throws InterruptedException {
        process.destroyForcibly().waitFor();
        all.remove(process);
    }
}
