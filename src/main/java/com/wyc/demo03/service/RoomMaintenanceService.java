package com.wyc.demo03.service;

import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.RoomMaintenance;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class RoomMaintenanceService {
    private final RoomMaintenanceMapper mapper;
    private final MeetingRoomService rooms;
    private final ReservationMapper reservations;
    private final Clock clock;

    public List<Map<String, Object>> upcoming() {
        return mapper.findUpcoming(LocalDateTime.now(clock));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Reservation> schedule(Long roomId, LocalDateTime start, LocalDateTime end, String reason, Long adminId) {
        if (roomId == null || rooms.getByIdForUpdate(roomId) == null) {
            throw new IllegalArgumentException("会议室不存在");
        }
        if (start == null || end == null || start.isBefore(LocalDateTime.now(clock)) || !start.isBefore(end)) {
            throw new IllegalArgumentException("请选择未来的维护时段，结束时间必须晚于开始时间");
        }
        if (reason == null || reason.isBlank() || reason.strip().length() > 200) {
            throw new IllegalArgumentException("请填写维护原因（最多 200 字）");
        }
        if (mapper.hasOverlapForUpdate(roomId, start, end)) {
            throw new IllegalStateException("该时段与已有维护安排重叠");
        }
        List<Reservation> conflicts = reservations.findMaintenanceConflicts(roomId, start, end);
        if (!conflicts.isEmpty()) {
            return conflicts;
        }
        RoomMaintenance window = new RoomMaintenance();
        window.setRoomId(roomId);
        window.setStartTime(start);
        window.setEndTime(end);
        window.setReason(reason.strip());
        window.setCreatedBy(adminId);
        mapper.insert(window);
        return List.of();
    }

    public boolean endLegacyMaintenance(Long roomId) {
        return rooms.lambdaUpdate()
                .eq(MeetingRoom::getId, roomId)
                .eq(MeetingRoom::getRoomStatus, 1)
                .set(MeetingRoom::getRoomStatus, 0)
                .update();
    }

    @Transactional
    public boolean remove(Long id) {
        RoomMaintenance window = mapper.selectById(id);
        return window != null && rooms.getByIdForUpdate(window.getRoomId()) != null && mapper.deleteById(id) == 1;
    }
}
