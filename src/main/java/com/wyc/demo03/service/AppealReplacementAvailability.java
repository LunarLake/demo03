package com.wyc.demo03.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.SlotSchema;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.ReservationSlot;
import com.wyc.demo03.entity.RoomMaintenance;
import com.wyc.demo03.mapper.AppealMapper;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.ReservationSlotMapper;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** 供复核表单查询可用时段，提交时仍由预约服务重新校验并占位。 */
@Service
@RequiredArgsConstructor
public class AppealReplacementAvailability {
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final AppealMapper appealMapper;
    private final MeetingRoomMapper meetingRoomMapper;
    private final ReservationMapper reservationMapper;
    private final ReservationSlotMapper slotMapper;
    private final RoomMaintenanceMapper maintenanceMapper;
    private final SlotSchema slotSchema;
    private final Clock clock;

    public record DateRange(LocalDate first, LocalDate last) {
    }

    /** 每个连续空闲区间包含从开始到结束的全部单元边界。 */
    public record Availability(List<List<String>> windows, int minUnits, int maxUnits) {
    }

    private record TimeRange(LocalDateTime start, LocalDateTime end) {
        boolean overlaps(LocalDateTime slotStart, LocalDateTime slotEnd) {
            return start.isBefore(slotEnd) && end.isAfter(slotStart);
        }
    }

    public DateRange dateRange() {
        LocalDate today = LocalDate.now(clock);
        return new DateRange(today, today.plusDays(slotSchema.maxAdvanceDays()));
    }

    @Transactional(readOnly = true)
    public Availability forRoom(Long appealId, Long roomId, LocalDate day) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (day.isBefore(now.toLocalDate()) || day.isAfter(now.toLocalDate().plusDays(slotSchema.maxAdvanceDays()))) {
            throw new IllegalArgumentException("请选择预约开放日期内的日期");
        }
        Appeal appeal = appealMapper.selectById(appealId);
        if (appeal == null || appeal.isDecided() || !Appeal.TargetType.RESERVATION.name().equals(appeal.getTargetType())) {
            throw new IllegalArgumentException("仅待复核的预约申诉可以查询替代时段");
        }
        Reservation original = reservationMapper.selectById(appeal.getTargetId());
        if (original == null) {
            throw new IllegalArgumentException("原预约不存在，无法安排替代预约");
        }
        MeetingRoom room = meetingRoomMapper.selectById(roomId);
        if (room == null || !Integer.valueOf(0).equals(room.getRoomStatus())) {
            throw new IllegalArgumentException("房间不存在或正在维护，请换一间房");
        }
        int attendees = original.getAttendeeCount() == null ? 1 : original.getAttendeeCount();
        if (attendees <= 0 || room.getCapacity() == null || attendees > room.getCapacity()) {
            throw new IllegalArgumentException("房间容量不足，原预约有 " + attendees + " 人，请另选房间");
        }

        int slots = slotSchema.slotsPerDay();
        LocalDateTime open = slotSchema.startOf(day, 0);
        LocalDateTime close = slotSchema.startOf(day, slots);
        Set<Integer> occupied = slotMapper.findInRange(roomId, day, 0, slots).stream()
                .map(ReservationSlot::getSlotIndex).collect(Collectors.toSet());
        List<TimeRange> blocked = new ArrayList<>();
        reservationMapper.selectList(Wrappers.<Reservation>lambdaQuery()
                .select(Reservation::getStartTime, Reservation::getEndTime)
                .eq(Reservation::getRoomId, roomId)
                .in(Reservation::getReservationStatus, ReservationStatus.APPROVED.code(), ReservationStatus.CHECKED_IN.code())
                .lt(Reservation::getStartTime, close).gt(Reservation::getEndTime, open))
                .forEach(r -> blocked.add(new TimeRange(r.getStartTime(), r.getEndTime())));
        maintenanceMapper.selectList(Wrappers.<RoomMaintenance>lambdaQuery()
                .select(RoomMaintenance::getStartTime, RoomMaintenance::getEndTime)
                .eq(RoomMaintenance::getRoomId, roomId)
                .lt(RoomMaintenance::getStartTime, close).gt(RoomMaintenance::getEndTime, open))
                .forEach(m -> blocked.add(new TimeRange(m.getStartTime(), m.getEndTime())));

        List<List<String>> windows = new ArrayList<>();
        List<String> boundaries = new ArrayList<>();
        for (int index = 0; index < slots; index++) {
            LocalDateTime start = slotSchema.startOf(day, index);
            LocalDateTime end = slotSchema.endOf(day, index);
            boolean free = !start.isBefore(now) && !occupied.contains(index)
                    && blocked.stream().noneMatch(range -> range.overlaps(start, end));
            if (free) {
                if (boundaries.isEmpty()) {
                    boundaries.add(start.format(HH_MM));
                }
                boundaries.add(end.format(HH_MM));
            } else if (!boundaries.isEmpty()) {
                addWindow(windows, boundaries);
                boundaries = new ArrayList<>();
            }
        }
        addWindow(windows, boundaries);
        return new Availability(windows, slotSchema.minUnits(), slotSchema.maxUnits());
    }

    private void addWindow(List<List<String>> windows, List<String> boundaries) {
        if (boundaries.size() > slotSchema.minUnits()) {
            windows.add(boundaries);
        }
    }
}
