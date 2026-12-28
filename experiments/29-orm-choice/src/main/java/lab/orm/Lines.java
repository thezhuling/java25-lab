package lab.orm;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** Lines of code per version and task. Not counted: imports, package, blank lines, comments, XML header, and the class with main(). */
class Lines {
    static final List<String> TASKS = List.of("Rule", "Quote", "Search", "Report");

    static void print() throws Exception {
        System.out.println("\n=== 2. P7 lines of code, and characters without white space at the ends of a line");
        System.out.printf("%-34s%14s%14s%14s%14s%14s%n", "", "rule", "quote", "search", "report", "total");
        for (var stack : Main.STACKS) {
            var cells = new long[5][2];
            for (int i = 0; i < 4; i++) {
                for (var file : files(stack + "/" + TASKS.get(i) + "*")) add(cells[i], file.lines().toList(), "");
                // the records are used by all four, but these annotations are there for Spring Data JDBC alone
                if (stack.equals("datajdbc")) for (var name : List.of(List.of("Rule"), List.of("Quote", "Offer"), List.of("Hit"), List.<String>of()).get(i))
                    for (var file : files("model/" + name + ".java")) add(cells[i], file.lines().toList(), "@");
                if (stack.equals("mybatis") && i == 0) for (var file : files("mybatis/Key.java")) add(cells[i], file.lines().toList(), "");
                for (int k = 0; k < 2; k++) cells[4][k] += cells[i][k];
            }
            System.out.printf("%-34s", stack);
            for (var c : cells) System.out.printf("%14s", c[0] + " / " + c[1]);
            System.out.println();
            long stores = 0, conversion = 0;
            for (var file : files(stack + "/*.java")) {
                var sum = new long[2];
                add(sum, file.lines().toList(), "");
                if (file.contains("Store implements")) stores += sum[0];
                if (file.contains(" of(") && file.contains("@Entity")) {
                    var part = new long[2];
                    add(part, file.lines().dropWhile(l -> !l.contains(" of(")).toList(), "");
                    conversion += part[0] - 1;      // without the brace that closes the class
                }
            }
            System.out.println("   of these lines: " + stores + " in the *Store classes that implement the shared interfaces" + (conversion == 0 ? "" : ", " + conversion + " convert between entity and record"));
        }
    }

    static List<String> files(String pattern) throws Exception {
        var list = new ArrayList<String>();
        for (var r : new PathMatchingResourcePatternResolver().getResources("classpath*:sources/" + pattern)) list.add(r.getContentAsString(StandardCharsets.UTF_8));
        if (list.isEmpty()) throw new IllegalStateException("no sources for " + pattern);
        return list;
    }

    static void add(long[] sum, List<String> lines, String prefix) {
        for (var line : lines) {
            var l = line.strip();
            if (l.isEmpty() || l.startsWith("import ") || l.startsWith("package ") || l.startsWith("//") || l.startsWith("/*") || l.startsWith("*") || l.startsWith("<?") || l.startsWith("<!") || !l.startsWith(prefix)) continue;
            sum[0]++;
            sum[1] += l.length();
        }
    }
}
