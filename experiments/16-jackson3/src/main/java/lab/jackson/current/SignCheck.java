package lab.jackson.current;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import lab.jackson.shared.Text;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls lab.modern.sign.OfferSigner of the learner. Prints the text and the signature for every
 * offer under several configurations.
 */
public class SignCheck {
  static final String SIGNER = "lab.modern.sign.OfferSigner", OFFER = "lab.modern.model.Offer";

  public static void main(String[] offers) throws Exception {
    for (var config :
        List.of(
            "",
            NewSide.USE_2_DEFAULTS,
            "--spring.jackson.property-naming-strategy=SNAKE_CASE"
                + " --spring.jackson.default-property-inclusion=non_null"
                + " --spring.jackson.serialization.indent-output=true"
                + " --spring.jackson.time-zone=Asia/Shanghai"))
      for (int i = 0; i < offers.length; i++) {
        try (var context =
            new org.springframework.boot.SpringApplication(
                Class.forName(SIGNER),
                org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration.class) {
              {
                setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);
                setLogStartupInfo(false);
              }
            }.run(
                ("--spring.main.banner-mode=off --logging.level.root=error"
                        + " --spring.config.name=none "
                        + config)
                    .trim()
                    .split(" "))) {
          Text.emit(
              "learner",
              config.isEmpty() ? "default settings" : config,
              String.valueOf(i),
              call(context, "payload", offers[i]),
              call(context, "sign", offers[i]));
        } catch (Exception e) {
          Text.emit("learner", config, String.valueOf(i), "! " + Text.error(e), "-");
        }
      }
  }

  static String call(ConfigurableApplicationContext context, String method, String offer)
      throws Exception {
    var signer = context.getBean(Class.forName(SIGNER));
    var type = Class.forName(OFFER);
    // read by a mapper of our own, so the class may be a record or not
    var value = JsonMapper.builder().build().readValue(offer, type);
    var m = signer.getClass().getDeclaredMethod(method, type);
    m.setAccessible(true);
    try {
      return (String) m.invoke(signer, value);
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof Exception x ? x : e;
    }
  }
}
