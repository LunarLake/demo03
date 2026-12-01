package com.wyc.demo03.service.impl;

import com.wyc.demo03.entity.Log;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.mapper.LogMapper;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * MeetingRoomServiceImpl（房间资料与删除守卫）与 LogServiceImpl 的单元测试。
 */
@ExtendWith(MockitoExtension.class)
class MeetingRoomAndLogServiceTest {

    @Mock
    private MeetingRoomMapper meetingRoomMapper;
    @Mock
    private ReservationMapper reservationMapper;
    @Mock
    private LogMapper logMapper;

    private MeetingRoomServiceImpl meetingRoomService;
    private LogServiceImpl logService;

    @BeforeEach
    void setUp() {
        meetingRoomService = new MeetingRoomServiceImpl(reservationMapper, mock(com.wyc.demo03.mapper.RoomMaintenanceMapper.class), java.time.Clock.systemUTC());
        ReflectionTestUtils.setField(meetingRoomService, "baseMapper", meetingRoomMapper);

        logService = new LogServiceImpl();
        ReflectionTestUtils.setField(logService, "baseMapper", logMapper);
    }

    @Test
    void saveInsertsRoomWithoutLegacyMaintenance() {
        MeetingRoom room = roomWithStatus(1);
        room.setId(null);
        when(meetingRoomMapper.insert(room)).thenReturn(1);

        assertTrue(meetingRoomService.save(room));
        assertEquals(0, room.getRoomStatus());
    }

    @ParameterizedTest
    @CsvSource({
            ",6,会议室名称不能为空白",
            "'   ',6,会议室名称不能为空白",
            "'\u00a0\u3000',6,会议室名称不能为空白",
            "会议室,,容纳人数必须是正整数",
            "会议室,0,容纳人数必须是正整数",
            "会议室,-1,容纳人数必须是正整数"
    })
    void roomWritesRejectInvalidFields(String name, Integer capacity, String message) {
        MeetingRoom room = new MeetingRoom();
        room.setId(1L);
        room.setRoomName(name);
        room.setCapacity(capacity);

        assertEquals(message, assertThrows(IllegalArgumentException.class,
                () -> meetingRoomService.save(room)).getMessage());
        assertEquals(message, assertThrows(IllegalArgumentException.class,
                () -> meetingRoomService.updateRoom(room)).getMessage());
        verifyNoInteractions(meetingRoomMapper, reservationMapper);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void updateRoomOnlyWritesBasicInfo(int status) {
        MeetingRoom room = roomWithStatus(status);
        when(meetingRoomMapper.updateById(room)).thenReturn(1);

        assertEquals("success", meetingRoomService.updateRoom(room));
        assertNull(room.getRoomStatus());
        verifyNoInteractions(reservationMapper);
    }

    @Test
    void updateRoomReportsMissingWhenNoRowWasUpdated() {
        MeetingRoom room = roomWithStatus(0);
        when(meetingRoomMapper.updateById(room)).thenReturn(0);

        assertEquals("not_found", meetingRoomService.updateRoom(room));
    }

    // ============ MeetingRoomServiceImpl.deleteRoom ============

    @Test
    void deleteRoomRejectsWhenActiveReservationsExist() {
        when(meetingRoomMapper.selectByIdForUpdate(1L)).thenReturn(roomWithStatus(0));
        when(reservationMapper.selectCount(any())).thenReturn(3L);

        assertEquals("has_active:3", meetingRoomService.deleteRoom(1L));
        verify(meetingRoomMapper, never()).deleteById(1L);
    }

    @Test
    void deleteRoomRejectsWhenOnlyHistoricalReservationsExist() {
        when(meetingRoomMapper.selectByIdForUpdate(1L)).thenReturn(roomWithStatus(1));
        when(reservationMapper.hasReservationsForRoom(1L)).thenReturn(true);

        assertEquals("has_history", meetingRoomService.deleteRoom(1L));
        verify(meetingRoomMapper, never()).deleteById(1L);
    }

    @Test
    void deleteRoomRejectsWhenDevicesAreBound() {
        when(meetingRoomMapper.selectByIdForUpdate(1L)).thenReturn(roomWithStatus(1));
        when(meetingRoomMapper.hasBoundDevices(1L)).thenReturn(true);

        assertEquals("has_bound_devices", meetingRoomService.deleteRoom(1L));
        verify(meetingRoomMapper, never()).deleteById(1L);
    }

    @Test
    void deleteRoomProceedsWhenNoDependenciesExist() {
        when(meetingRoomMapper.selectByIdForUpdate(1L)).thenReturn(roomWithStatus(0));
        when(meetingRoomMapper.deleteById(1L)).thenReturn(1);

        assertEquals("success", meetingRoomService.deleteRoom(1L));
        verify(meetingRoomMapper).deleteById(1L);
    }

    @Test
    void deleteRoomReportsMissingWhenTheRoomDoesNotExist() {
        assertEquals("not_found", meetingRoomService.deleteRoom(1L));
        verifyNoInteractions(reservationMapper);
        verify(meetingRoomMapper, never()).deleteById(1L);
    }

    private MeetingRoom roomWithStatus(int status) {
        MeetingRoom room = new MeetingRoom();
        room.setId(1L);
        room.setRoomName("会议室");
        room.setCapacity(6);
        room.setRoomStatus(status);
        return room;
    }

    // ============ LogServiceImpl ============

    @Test
    void saveAsyncDelegatesToBaseMapper() {
        // Arrange
        Log sysLog = new Log();
        sysLog.setUsername("admin");
        when(logMapper.insert(any(Log.class))).thenReturn(1);

        // Act
        logService.saveAsync(sysLog);

        // Assert
        verify(logMapper).insert(sysLog);
    }

}
