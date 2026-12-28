package lab.testing.run;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import org.junit.platform.engine.DiscoveryIssue;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.LauncherDiscoveryListener;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.springframework.core.NestedExceptionUtils;

/** One JVM per variant: runs the given test classes with the JUnit Platform, the way Maven does. */
class Child {
    public static void main(String[] args) throws Exception {
        int exit = 0;
        try {
            if (args[0].equals("databases")) Databases.run();
            else tests(args[0], Arrays.copyOfRange(args, 1, args.length));
        } catch (Throwable e) {
            e.printStackTrace();
            exit = 1;
        } finally {
            Mysql.stopAll();   // Ryuk would do it too, but only some seconds after this process has ended
        }
        System.exit(exit);
    }

    static void tests(String engine, String[] names) throws Exception {
        var summary = new SummaryGeneratingListener();
        var issues = new LauncherDiscoveryListener() {
            @Override
            public void issueEncountered(UniqueId engineId, DiscoveryIssue issue) {
                Report.line("issue " + issue.severity() + ": " + issue.message());
            }
        };
        long t = System.nanoTime();
        var request = LauncherDiscoveryRequestBuilder.request().filters(EngineFilter.includeEngines(engine)).listeners(issues);
        for (var name : names) request.selectors(selectClass(name));
        LauncherFactory.create().execute(request.build(), summary);
        long ms = (System.nanoTime() - t) / 1_000_000;

        var s = summary.getSummary();
        for (var f : s.getFailures()) {
            var root = NestedExceptionUtils.getMostSpecificCause(f.getException());
            Report.line("failed " + f.getTestIdentifier().getUniqueId().replaceAll(".*\\$(\\w+)].*", "$1") + ": " + root.getClass().getSimpleName() + ": " + root.getMessage());
            f.getException().printStackTrace();
        }
        Report.line("tests " + s.getTestsSucceededCount() + " passed, " + s.getTestsFailedCount() + " failed");
        Report.line("ms " + ms);
        Report.line("beans " + Contexts.beans);
        Report.line("containers " + Mysql.created.size());
        Report.line("contexts " + Contexts.startMs.toString().replaceAll("[\\[\\],]", ""));
        if (s.getFailures().isEmpty()) return;
        var w = new StringWriter();
        s.printFailuresTo(new PrintWriter(w), 3);
        System.err.println(w);
    }
}
