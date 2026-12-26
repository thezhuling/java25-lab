package lab.records;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
interface RouteMapper {
    record Leg(String origin, String destination) {}

    @Select("select origin, destination from offer_row limit 1")
    Leg inOrder();

    /** Same columns, other order. Both are strings, so nothing can fail to convert. */
    @Select("select destination, origin from offer_row limit 1")
    Leg swapped();

    @Select("select destination, origin from offer_row limit 1")
    Leg swappedByName();
}
