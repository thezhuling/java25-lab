package lab.orm.mybatis;

import java.time.LocalDate;
import java.util.List;
import lab.orm.model.RouteRank;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface ReportMapper {
    List<RouteRank> topCarriers(LocalDate from, LocalDate to);
}
