package lab.bulk;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;

/** What the batch of JdbcClient does and does not do. Counts only. */
class Probes {
  static void client() throws Exception {
    Db.sql(Db.TABLE.formatted("fare_probe", ""));
    System.out.println();
    try (var pool = Db.pool(1, Map.of("rewriteBatchedStatements", "true"))) {
      var client = JdbcClient.create(pool);
      String sql = Fare.INSERT_NAMED.formatted("fare_probe");

      var before = Db.sent(pool, 1, false);
      var counts = client.sql(sql).batch().entries(Fare.list(5000)).update();
      var sent = Db.sent(pool, 1, true).minus(before);
      System.out.printf(
          "P3  JdbcClient, 5000 rows in one batch: %d INSERT; update() returns %d numbers, all %s,"
              + " their sum is %d%n",
          sent.inserts(),
          counts.length,
          Arrays.stream(counts).distinct().boxed().toList(),
          Arrays.stream(counts).sum());

      before = Db.sent(pool, 1, false);
      client.sql(sql).batch().entries(Fare.list(1000)).update();
      var without = Db.sent(pool, 1, true).minus(before);
      Db.sql("truncate table lesson_33.fare_probe");
      before = Db.sent(pool, 1, false);
      var keys = new GeneratedKeyHolder();
      client.sql(sql).batch().entries(Fare.list(1000)).update(keys);
      var with = Db.sent(pool, 1, true).minus(before);
      int right = 0;
      List<Map<String, Object>> list = keys.getKeyList();
      for (int i = 0; i < list.size(); i++) {
        long id = ((Number) list.get(i).values().iterator().next()).longValue();
        var flight =
            client
                .sql("select flight_no from fare_probe where id = ?")
                .param(id)
                .query(String.class)
                .single();
        if (flight.equals(Fare.of(i).flightNo())) right++;
      }
      System.out.printf(
          "P3  1000 rows, no transaction: %d commands without keys, %d with keys; %d keys, %d"
              + " belong to the right row%n",
          without.commands(), with.commands(), list.size(), right);
    }
  }
}
