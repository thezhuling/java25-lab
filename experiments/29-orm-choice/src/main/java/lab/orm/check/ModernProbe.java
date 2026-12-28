package lab.orm.check;

import java.lang.reflect.InvocationTargetException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;

/** Runs inside modern, put there with loader.path and spring.main.sources. Calls the beans of the exercise by reflection. */
public class ModernProbe implements ApplicationRunner {
    private final ApplicationContext context;

    public ModernProbe(ApplicationContext context) { this.context = context; }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        System.out.println("R open-in-view=" + context.getEnvironment().getProperty("spring.jpa.open-in-view"));
        for (String line; (line = IO.readln()) != null; ) {
            var c = line.split(" ");
            String answer;
            try {
                var type = Class.forName("lab.modern.store.RouteSummaries");
                var bean = c[0].equals("default") ? context.getBean(type) : context.getBean(c[0], type);
                var method = type.getMethod("latest", String.class, String.class, int.class);
                method.setAccessible(true);
                answer = String.valueOf(c.length == 1 ? bean == context.getBean("jpaRouteSummaries") : method.invoke(bean, c[1], c[2], Integer.parseInt(c[3])));
            } catch (InvocationTargetException e) {
                answer = "throws " + e.getCause();
            } catch (Exception | LinkageError e) {
                answer = "throws " + e;
            }
            System.out.println("R " + answer.replaceAll("\\s+", " "));
        }
        System.exit(0);     // otherwise the web server keeps modern alive
    }
}
