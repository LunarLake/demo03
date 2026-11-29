package com.wyc.demo03.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wyc.demo03.config.DoorProperties;
import com.wyc.demo03.config.MqttProperties;
import com.wyc.demo03.config.SlotProperties;
import com.wyc.demo03.device.DoorController;
import com.wyc.demo03.device.ScreenPayloadBuilder;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.entity.CheckinCode;
import com.wyc.demo03.entity.Device;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.mapper.DeviceMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.service.CheckinCodeService;
import com.wyc.demo03.service.DeviceCommandService;
import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MqttDeviceNotifierTest {

    private static final String DEVICE_CODE = "ROOM-A-01";
    private static final String TOPIC = MqttTopics.snapshot(DEVICE_CODE);
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 29, 14, 0);

    @Mock private DeviceMapper deviceMapper;
    @Mock private ReservationMapper reservationMapper;
    @Mock private DeviceCommandService deviceCommandService;
    @Mock private DoorController doorController;
    @Mock private MqttGateway gateway;
    @Mock private CheckinCodeService checkinCodeService;

    private final MutableClock clock = MutableClock.at(START);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private MqttDeviceNotifier notifier;

    @BeforeEach
    void setUp() {
        Device device = new Device();
        device.setDeviceCode(DEVICE_CODE);
        device.setRoomId(1L);
        device.setSecret("test-secret");
        when(deviceMapper.findBound()).thenReturn(List.of(device));
        when(gateway.isConnected()).thenReturn(true);
        ScreenPayloadBuilder builder = new ScreenPayloadBuilder(checkinCodeService, new SlotProperties(), clock);
        notifier = new MqttDeviceNotifier(deviceMapper, reservationMapper, deviceCommandService, doorController,
                gateway, new MqttProperties(), new DoorProperties(), builder, objectMapper, clock);
    }

    @Test
    void publishesCodeAtStartAndClearsItAtCutoffWithoutRepublishingTheCountdown() throws Exception {
        Reservation reservation = new Reservation();
        reservation.setId(42L);
        reservation.setStartTime(START);
        reservation.setEndTime(START.plusHours(1));
        reservation.setReservationStatus(ReservationStatus.APPROVED.code());
        when(reservationMapper.findCurrentForRoom(eq(1L), any())).thenAnswer(call -> {
            LocalDateTime now = call.getArgument(1);
            return now.isBefore(START) || !now.isBefore(reservation.getEndTime()) ? null : reservation;
        });
        CheckinCode code = new CheckinCode();
        code.setCode("4821");
        when(checkinCodeService.findByReservationId(42L)).thenReturn(code);

        clock.set(START.minusSeconds(1));
        notifier.refreshChangedScreens();
        clock.set(START);
        notifier.refreshChangedScreens();
        clock.set(START.plusSeconds(2));
        notifier.refreshChangedScreens();
        clock.set(START.plusMinutes(5));
        notifier.refreshChangedScreens();
        clock.set(START.plusHours(1));
        notifier.refreshChangedScreens();

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(4)).publish(eq(TOPIC), json.capture(), eq(1), eq(true));
        List<String> snapshots = json.getAllValues();
        assertEquals("status=FREE", payload(snapshots.get(0)));
        assertTrue(payload(snapshots.get(1)).contains(";code=4821"));
        assertTrue(payload(snapshots.get(2)).contains("status=APPROVED"));
        assertFalse(payload(snapshots.get(2)).contains(";code="));
        assertEquals("status=FREE", payload(snapshots.get(3)));
    }

    @Test
    void emptyRoomAnnouncesTodayNextReservationWithoutCreatingBinding() throws Exception {
        Reservation next = new Reservation();
        next.setId(42L);
        next.setStartTime(START.plusMinutes(15));
        next.setEndTime(START.plusMinutes(30));
        when(reservationMapper.findNextForRoom(1L, START, START.toLocalDate().plusDays(1).atStartOfDay()))
                .thenReturn(next);

        notifier.refreshAll();

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(gateway).publish(eq(TOPIC), json.capture(), eq(1), eq(true));
        MqttEnvelope snapshot = objectMapper.readValue(json.getValue(), MqttEnvelope.class);
        assertEquals(null, snapshot.getReservationId());
        assertEquals("status=FREE;nextStartsAt=2026-11-29T14:15:00;nextEndsAt=2026-11-29T14:30:00",
                snapshot.getPayload());
    }

    @Test
    void fullRefreshStillResendsUnchangedSnapshots() {
        notifier.refreshAll();
        notifier.refreshChangedScreens();
        notifier.refreshAll();

        verify(gateway, times(2)).publish(eq(TOPIC), anyString(), eq(1), eq(true));
    }

    @Test
    void retriesUnchangedSnapshotWhenPreviousPublishFailed() {
        doThrow(new IllegalStateException("broker disconnected while publishing"))
                .doNothing().when(gateway).publish(eq(TOPIC), anyString(), eq(1), eq(true));

        notifier.refreshChangedScreens();
        notifier.refreshChangedScreens();
        notifier.refreshChangedScreens();

        verify(gateway, times(2)).publish(eq(TOPIC), anyString(), eq(1), eq(true));
    }

    private String payload(String json) throws Exception {
        return objectMapper.readValue(json, MqttEnvelope.class).getPayload();
    }
}
