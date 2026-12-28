package lab.orm.jpa;

import java.time.LocalDate;
import java.util.List;
import lab.orm.model.RouteRank;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.repository.Repository;

interface ReportRepository extends Repository<QuoteEntity, Long> {
    @NativeQuery("""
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
