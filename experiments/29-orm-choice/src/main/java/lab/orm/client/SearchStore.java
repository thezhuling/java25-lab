package lab.orm.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import lab.orm.model.Filter;
import lab.orm.model.Hit;
import lab.orm.model.Search;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class SearchStore implements Search {
  private final JdbcClient jdbc;

  @Override
  public List<Hit> find(Filter f) {
    var where = new ArrayList<String>();
    var params = new HashMap<String, Object>();
    if (f.carrier() != null) {
      where.add("carrier = :carrier");
      params.put("carrier", f.carrier());
    }
    if (f.cabin() != null) {
      where.add("cabin = :cabin");
      params.put("cabin", f.cabin());
    }
    if (f.maxPrice() != null) {
      where.add("price <= :maxPrice");
      params.put("maxPrice", f.maxPrice());
    }
    if (!f.suppliers().isEmpty()) {
      where.add("supplier in (:suppliers)");
      params.put("suppliers", f.suppliers());
    }
    return jdbc.sql(
            "select id, supplier, flight_no, carrier, cabin, price from quote_offer"
                + (where.isEmpty() ? "" : " where " + String.join(" and ", where))
                + " order by price, id limit 20")
        .params(params)
        .query(Hit.class)
        .list();
  }
}
