import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/// Your exercise starts here: this version can be attacked in two places.
public class AccountSearch {
  /// Table `account (id, owner, balance, secret)`. Callers may sort by `id` or `balance`.
  public static List<Integer> ids(Connection c, String owner, String sortBy) throws SQLException {
    var sql =
        "select id from account where owner = " + c.enquoteLiteral(owner) + " order by " + sortBy;
    try (var s = c.createStatement();
        var rows = s.executeQuery(sql)) {
      var ids = new ArrayList<Integer>();
      while (rows.next()) ids.add(rows.getInt(1));
      return ids;
    }
  }
}
