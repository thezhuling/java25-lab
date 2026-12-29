package lab.orm.client;

import java.time.LocalDate;
import java.util.List;
import lab.orm.model.Reports;
import lab.orm.model.RouteRank;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class ReportStore implements Reports {
  private final JdbcClient jdbc;

  @Override
  public List<RouteRank> topCarriers(LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            select origin, destination, carrier, offers, lowest, average, place from (
              select q.origin, q.destination, o.carrier, count(*) offers, min(o.price) lowest, round(avg(o.price), 2) average,
                     rank() over (partition by q.origin, q.destination order by min(o.price), o.carrier) place
              from quote q join quote_offer o on o.quote_id = q.id
              where q.depart_date between :from and :to
              group by q.origin, q.destination, o.carrier) ranked
            where place <= 3
            order by origin, destination, place
            """)
        .param("from", from)
        .param("to", to)
        .query(RouteRank.class)
        .list();
  }
}
