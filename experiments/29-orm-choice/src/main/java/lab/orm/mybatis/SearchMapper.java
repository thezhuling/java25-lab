package lab.orm.mybatis;

import java.util.List;
import lab.orm.model.Filter;
import lab.orm.model.Hit;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface SearchMapper {
    List<Hit> find(Filter filter);
}
