package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.RoomMaintenance;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface RoomMaintenanceMapper extends BaseMapper<RoomMaintenance> {
    @Select("SELECT * FROM t_room_maintenance WHERE start_time < #{end} AND end_time > #{start}")
    List<RoomMaintenance> findOverlappingOnDate(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Select("SELECT EXISTS(SELECT 1 FROM t_room_maintenance WHERE room_id = #{roomId} "
            + "AND start_time < #{end} AND end_time > #{start} LIMIT 1 FOR UPDATE)")
    boolean hasOverlapForUpdate(@Param("roomId") Long roomId, @Param("start") LocalDateTime start,
                             @Param("end") LocalDateTime end);

    @Select("SELECT EXISTS(SELECT 1 FROM t_room_maintenance WHERE room_id = #{roomId} AND end_time > #{now} LIMIT 1 FOR UPDATE)")
    boolean hasUpcomingForUpdate(@Param("roomId") Long roomId, @Param("now") LocalDateTime now);

    @Select("SELECT w.*, m.room_name AS roomName FROM t_room_maintenance w "
            + "JOIN t_meeting_room m ON m.id = w.room_id WHERE w.end_time > #{now} ORDER BY w.start_time, w.id")
    List<Map<String, Object>> findUpcoming(@Param("now") LocalDateTime now);
}
