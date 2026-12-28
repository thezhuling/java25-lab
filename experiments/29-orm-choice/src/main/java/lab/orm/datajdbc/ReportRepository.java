package lab.orm.datajdbc;

import java.time.LocalDate;
import java.util.List;
import lab.orm.model.Quote;
import lab.orm.model.RouteRank;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface ReportRepository extends Repository<Quote, Long> {
    @Query("""
            select origin, destination, carrier, offers, lowest, average, place from (
              select q.origin, q.destination, o.carrier, count(*) offers, min(o.price) lowest, round(avg(o.price), 2) average,
                     rank() over (partition by q.origin, q.destination order by min(o.price), o.carrier) place
              from quote q join quote_offer o on o.quote_id = q.id
              where q.depart_date between :from and :to
              group by q.origin, q.destination, o.carrier) ranked
            where place <= 3
            order by origin, destination, place
            """)
    List<RouteRank> topCarriers(LocalDate from, LocalDate to);
}
