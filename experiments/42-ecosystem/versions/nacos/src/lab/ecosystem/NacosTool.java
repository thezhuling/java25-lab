package lab.ecosystem;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.PropertyKeyConst;
import java.util.Properties;

/**
 * The operator's side: publishes configuration and looks at the registry. A new client per command,
 * so an answer never comes from a cache.
 */
public class NacosTool {
  static final String GROUP = "DEFAULT_GROUP";

  public static void main(String[] args) throws Exception {
    var properties = new Properties();
    properties.put(PropertyKeyConst.SERVER_ADDR, System.getenv("LAB_NACOS"));
    var user = System.getenv("LAB_USER");
    if (user != null) {
      properties.put(PropertyKeyConst.USERNAME, user);
      properties.put(PropertyKeyConst.PASSWORD, System.getenv("LAB_PASSWORD"));
    }
    Commands.answer("READY");
    Commands.serve((command, argument) ->
        switch (command) {
          case "publish" -> put(properties, "lesson42.yaml", "lab:\n  limit: " + argument + "\n");
          case "put" -> {
            // "limits.yaml a: 1;b: 2", a semicolon per line break
            var parts = argument.split(" ", 2);
            yield put(properties, parts[0], parts[1].replace(";", "\n"));
          }
          case "register" -> {
            // stays connected: an ephemeral instance lives as long as its client
            NacosFactory.createNamingService(properties).registerInstance(argument, "127.0.0.1", 1);
            yield "registered";
          }
          case "instances" -> {
            var client = NacosFactory.createNamingService(properties);
            try {
              yield client.getAllInstances(argument).size();
            } finally {
              client.shutDown();
            }
          }
          default -> throw new IllegalArgumentException(command);
        });
    System.exit(0);
  }

  private static boolean put(Properties properties, String dataId, String content)
      throws Exception {
    var client = NacosFactory.createConfigService(properties);
    try {
      return client.publishConfig(dataId, GROUP, content, "yaml");
    } finally {
      client.shutDown();
    }
  }
}
