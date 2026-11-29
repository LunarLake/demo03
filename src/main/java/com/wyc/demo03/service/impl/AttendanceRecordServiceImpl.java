package com.wyc.demo03.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wyc.demo03.entity.AttendanceRecord;
import com.wyc.demo03.mapper.AttendanceRecordMapper;
import com.wyc.demo03.service.AttendanceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AttendanceRecordServiceImpl extends ServiceImpl<AttendanceRecordMapper, AttendanceRecord> implements AttendanceRecordService {

    private final Clock clock;

    @Override
    public AttendanceRecord findByReservationId(Long reservationId) {
        return baseMapper.findByReservationId(reservationId);
    }

    @Override
    public int countTodayCheckIn() {
        LocalDate today = LocalDate.now(clock);
        return baseMapper.countCheckInsBetween(today.atStartOfDay(), today.plusDays(1).atStartOfDay());
    }

    @Override
    public List<Map<String, Object>> countAttendanceRate() {
        return baseMapper.countAttendanceRate();
    }
}
