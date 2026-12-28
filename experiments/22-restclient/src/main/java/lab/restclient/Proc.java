package lab.restclient;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** A child JVM. Commands go to its stdin, answers are the stdout lines "R key=value|key=value". */
class Proc implements AutoCloseable {
    static final Set<Process> all = ConcurrentHashMap.newKeySet();
    static { Runtime.getRuntime().addShutdownHook(new Thread(() -> all.forEach(Process::destroyForcibly))); }

    final Process process;
    final Map<String, String> hello;
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
    private final PrintStream in;

    /** Everything in target/lib, with or without Apache. */
    Proc(boolean apache, List<String> jvm, Class<?> main, String... args) throws Exception {
        this(libs(p -> apache || !isApache(p)), jvm, main, args);
    }

    Proc(String libs, List<String> jvm, Class<?> main, String... args) throws Exception {
        var command = new ArrayList<>(List.of(java()));
        command.addAll(jvm);
        command.addAll(List.of("-cp", jar().resolveSibling("classes") + File.pathSeparator + libs, main.getName()));
        command.addAll(List.of(args));
        process = new ProcessBuilder(command).redirectErrorStream(true).start();
        all.add(process);
        in = new PrintStream(process.getOutputStream(), true);
        Thread.ofVirtual().start(() -> {
            try (var out = process.inputReader()) {
                for (String line; (line = out.readLine()) != null; ) if (line.startsWith("R ")) answers.add(line.substring(2)); else log.add(line);
            } catch (IOException e) { /* killed */ }
        });
        hello = answer(main.getSimpleName(), 30);
    }

    static String java() { return Path.of(System.getProperty("java.home"), "bin/java").toString(); }

    /** Children get target/classes: the manifest of the jar would pull in every library, also the one left out here. */
    static Path jar() { return Path.of(System.getProperty("java.class.path").split(File.pathSeparator)[0]).toAbsolutePath(); }

    /** httpclient5, httpcore5 and httpcore5-h2, nothing else. */
    static boolean isApache(Path p) { return p.getFileName().toString().startsWith("httpc"); }

    static String libs(Predicate<Path> wanted) throws IOException {
        try (var files = Files.list(jar().resolveSibling("lib"))) {
            return String.join(File.pathSeparator, files.filter(wanted).map(Path::toString).sorted().toList());
        }
    }

    Map<String, String> ask(String command) throws InterruptedException {
        in.println(command);
        return answer(command, 120);
    }

    long num(String command, String key) throws InterruptedException { return Long.parseLong(ask(command).get(key)); }

    private Map<String, String> answer(String question, int seconds) throws InterruptedException {
        String line = null;
        for (int i = 0; i < seconds * 10 && line == null; i++) {
            line = answers.poll(100, TimeUnit.MILLISECONDS);
            if (line == null && !process.isAlive() && answers.isEmpty()) break;
        }
        if (line == null) throw new IllegalStateException("no answer to " + question + "\n" + String.join("\n", log));
        var map = new HashMap<String, String>();
        for (var pair : line.split("\\|")) map.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
        return map;
    }

    interface Commands { String answer(String[] words) throws Exception; }

    /** The loop inside the child. */
    static void serve(String hello, Commands commands) throws Exception {
        System.out.println("R " + hello);
        for (var in = new Scanner(System.in); in.hasNextLine(); ) System.out.println("R " + commands.answer(in.nextLine().split(" ")));
        Runtime.getRuntime().halt(0);
    }

    @Override
    public void close() throws InterruptedException {
        process.destroyForcibly().waitFor();
        all.remove(process);
    }
}
