package com.wyc.demo03.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.wyc.demo03.entity.MeetingRoom;

public interface MeetingRoomService extends IService<MeetingRoom> {
    /** 调用方需持有事务，房间锁保持到预约或房间变更提交。 */
    MeetingRoom getByIdForUpdate(Long roomId);

    String deleteRoom(Long roomId);
    String updateRoom(MeetingRoom room);
}
