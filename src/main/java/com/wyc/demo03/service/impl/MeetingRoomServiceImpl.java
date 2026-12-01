package com.wyc.demo03.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import com.wyc.demo03.service.MeetingRoomService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MeetingRoomServiceImpl extends ServiceImpl<MeetingRoomMapper, MeetingRoom> implements MeetingRoomService {

    private final ReservationMapper reservationMapper;
    private final RoomMaintenanceMapper maintenanceMapper;
    private final Clock clock;

    @Override
    public MeetingRoom getByIdForUpdate(Long roomId) {
        return baseMapper.selectByIdForUpdate(roomId);
    }

    @Override
    public boolean save(MeetingRoom room) {
        validateRoom(room);
        return super.save(room);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String updateRoom(MeetingRoom room) {
        validateRoom(room);
        if (room.getId() == null) {
            return "not_found";
        }
        if (room.getRoomStatus() == 1) {
            MeetingRoom existing = baseMapper.selectByIdForUpdate(room.getId());
            if (existing == null) {
                return "not_found";
            }
            if (existing.getRoomStatus() != 1) {
                LambdaQueryWrapper<Reservation> wrapper = new LambdaQueryWrapper<>();
                wrapper.eq(Reservation::getRoomId, room.getId())
                       .in(Reservation::getReservationStatus, ReservationStatus.activeCodes());
                long activeCount = reservationMapper.selectCount(wrapper);
                if (activeCount > 0) {
                    return "has_active:" + activeCount;
                }
            }
        }
        return updateById(room) ? "success" : "not_found";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String deleteRoom(Long roomId) {
        if (baseMapper.selectByIdForUpdate(roomId) == null) {
            return "not_found";
        }
        if (maintenanceMapper.hasUpcomingForUpdate(roomId, LocalDateTime.now(clock))) {
            return "has_maintenance";
        }
        LambdaQueryWrapper<Reservation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Reservation::getRoomId, roomId)
               .in(Reservation::getReservationStatus, ReservationStatus.activeCodes());
        long activeCount = reservationMapper.selectCount(wrapper);
        if (activeCount > 0) {
            return "has_active:" + activeCount;
        }
        if (reservationMapper.hasReservationsForRoom(roomId)) {
            return "has_history";
        }
        if (baseMapper.hasBoundDevices(roomId)) {
            return "has_bound_devices";
        }
        return removeById(roomId) ? "success" : "not_found";
    }

    private void validateRoom(MeetingRoom room) {
        String name = room.getRoomName();
        if (name == null || name.codePoints()
                .allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) {
            throw new IllegalArgumentException("会议室名称不能为空白");
        }
        if (room.getCapacity() == null || room.getCapacity() <= 0) {
            throw new IllegalArgumentException("容纳人数必须是正整数");
        }
        Integer status = room.getRoomStatus();
        if (status == null || (status != 0 && status != 1)) {
            throw new IllegalArgumentException("请选择有效的会议室状态");
        }
    }
}
