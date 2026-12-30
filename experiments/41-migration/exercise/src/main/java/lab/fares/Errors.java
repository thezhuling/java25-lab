package lab.fares;

import java.util.Collections;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Our own error body: {"code": 404}. */
@RestController
public class Errors implements ErrorController {
  @RequestMapping("/error")
  public Map<String, Object> error(HttpServletRequest request) {
    Object status = request.getAttribute("javax.servlet.error.status_code");
    return Collections.singletonMap("code", status == null ? 200 : status);
  }
}
