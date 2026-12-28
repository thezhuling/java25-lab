package lab.testing.run;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/** Counts the application contexts that were started, registered in META-INF/spring.factories. */
public class Contexts implements ApplicationListener<ApplicationReadyEvent> {
    static final List<Long> startMs = Collections.synchronizedList(new ArrayList<>());
    static volatile int beans;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent e) {
        startMs.add(e.getTimeTaken().toMillis());
        beans = e.getApplicationContext().getBeanDefinitionCount();
    }
}
