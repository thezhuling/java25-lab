package lab.upgrade;

/** The two calls of an ordinary application, in one class file that runs on 25 and on 27. */
class QuotingChild {
  public static void main(String[] args) throws Exception {
    try (var pool = Db.pool();
        var c = pool.getConnection();
        var s = c.createStatement()) {
      var on = "R on " + Runtime.version().feature() + ", pool ";
      System.out.println(
          on
              + "Statement.enquoteLiteral  "
              + Quoting.tried(() -> s.enquoteLiteral(Quoting.ATTACK)));
      System.out.println(
          on
              + "Connection.enquoteLiteral "
              + Quoting.tried(() -> c.enquoteLiteral(Quoting.ATTACK)));
    }
  }
}
