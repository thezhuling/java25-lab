package lab.orm.datajdbc;

import java.time.LocalDate;
import java.util.List;
import lab.orm.model.Reports;
import lab.orm.model.RouteRank;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class ReportStore implements Reports {
    private final ReportRepository reports;

    @Override
    public List<RouteRank> topCarriers(LocalDate from, LocalDate to) {
        return reports.topCarriers(from, to);
    }
}
