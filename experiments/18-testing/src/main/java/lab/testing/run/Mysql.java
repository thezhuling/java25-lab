package lab.testing.run;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.testcontainers.mysql.MySQLContainer;

/** Containers with the server options of docker/compose.yml, at most 1 GB each. */
public class Mysql {
  static final List<MySQLContainer> created = new ArrayList<>();

  @SuppressWarnings("resource")
  public static synchronized MySQLContainer create() {
    var c =
        new MySQLContainer("mysql:8.4")
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withMemory(1L << 30))
            .withTmpFs(
                Map.of("/var/lib/mysql", "rw")) // data in memory, a test database need not survive
            .withCommand(
                "--character-set-server=utf8mb4",
                "--collation-server=utf8mb4_unicode_ci",
                "--innodb-flush-log-at-trx-commit=2",
                "--skip-log-bin");
    created.add(c);
    return c;
  }

  static void stopAll() {
    created.forEach(MySQLContainer::stop);
  }
}
