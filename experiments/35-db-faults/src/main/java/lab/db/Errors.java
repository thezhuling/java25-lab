package lab.db;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import org.springframework.transaction.TransactionSystemException;

/**
 * One line for an exception: the outermost class, what the pool says, the innermost cause. A
 * rollback that fails replaces the exception of the application, Spring keeps that one apart.
 */
class Errors {
  static String line(Throwable e) {
    var root = e;
    String state = "", pool = "", first = "";
    for (var t = e; t != null; t = t.getCause()) {
      root = t;
      if (t instanceof SQLException s && s.getSQLState() != null)
        state = " [" + s.getSQLState() + "/" + s.getErrorCode() + "]";
      if (t instanceof SQLTransientConnectionException && t.getCause() != null)
        pool = " " + t.getMessage().replaceAll(".*(\\(total=.*), waiting.*", "$1)");
      if (t instanceof TransactionSystemException s && s.getApplicationException() != null)
        first = "; before that " + line(s.getApplicationException());
    }
    var message = ("" + root.getMessage()).strip().replaceAll("\\s+", " ");
    message =
        message.replaceAll("after \\d+ms", "after N ms").replaceAll("waiting=\\d+", "waiting=N");
    if (message.length() > 150) message = message.substring(0, 150) + "...";
    return e.getClass().getSimpleName()
        + state
        + pool
        + (root == e ? "" : " <- " + root.getClass().getSimpleName())
        + ": "
        + message
        + first;
  }
}
