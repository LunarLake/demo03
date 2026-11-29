package com.wyc.demo03.service.impl;

import com.wyc.demo03.mapper.AttendanceRecordMapper;
import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AttendanceRecordServiceImplTest {

    @Test
    void countTodayCheckInUsesClockDateAndAdvancesAtMidnight() {
        LocalDate date = LocalDate.of(2026, 10, 20);
        MutableClock clock = new MutableClock(date.atTime(23, 59), ZoneId.of("Asia/Shanghai"));
        AttendanceRecordMapper mapper = mock(AttendanceRecordMapper.class);
        AttendanceRecordServiceImpl service = new AttendanceRecordServiceImpl(clock);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        when(mapper.countCheckInsBetween(date.atStartOfDay(), date.plusDays(1).atStartOfDay())).thenReturn(2);
        when(mapper.countCheckInsBetween(date.plusDays(1).atStartOfDay(), date.plusDays(2).atStartOfDay()))
                .thenReturn(1);

        assertEquals(2, service.countTodayCheckIn());
        clock.plusMinutes(1);
        assertEquals(1, service.countTodayCheckIn());

        verify(mapper).countCheckInsBetween(date.atStartOfDay(), date.plusDays(1).atStartOfDay());
        verify(mapper).countCheckInsBetween(date.plusDays(1).atStartOfDay(), date.plusDays(2).atStartOfDay());
    }
}
