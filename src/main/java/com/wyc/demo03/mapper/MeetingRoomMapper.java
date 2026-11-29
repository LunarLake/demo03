package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.MeetingRoom;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MeetingRoomMapper extends BaseMapper<MeetingRoom> {

    /** 在事务内锁住房间行，按数据库当前值检查状态和容量。 */
    @Select("SELECT * FROM t_meeting_room WHERE id = #{id} FOR UPDATE")
    MeetingRoom selectByIdForUpdate(@Param("id") Long id);

    @Select("SELECT EXISTS (SELECT 1 FROM t_device WHERE room_id = #{roomId})")
    boolean hasBoundDevices(@Param("roomId") Long roomId);
}
