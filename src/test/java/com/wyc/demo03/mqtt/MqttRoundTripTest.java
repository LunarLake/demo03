package com.wyc.demo03.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wyc.demo03.config.MqttProperties;
import com.wyc.demo03.config.SimulatorProperties;
import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.entity.Device;
import com.wyc.demo03.entity.DeviceCommand;
import com.wyc.demo03.mapper.DeviceMapper;
import com.wyc.demo03.service.DeviceCommandService;
import com.wyc.demo03.simulator.DeviceSimulator;
import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 端到端协议测试：后端发布 → 模拟器校验并执行 → 回执 → 后端结算。
 *
 * <p>跑在进程内总线上，但信封、HMAC、过期、去重、绑定这些**协议逻辑与真 Broker 完全一致**，
 * 所以它证明的是"接上 Mosquitto 后能通"，而不只是"代码能编译"。
 *
 * <p>覆盖计划里的 AC-16（重放）、AC-17（过期）、AC-26（篡改 HMAC）、AC-27（跨预约绑定）。
 */
class MqttRoundTripTest {

    private static final String DEVICE_CODE = "ROOM-A-01";
    private static final String SECRET = "test-secret";
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 10, 21, 10, 0);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MutableClock clock = MutableClock.at(T0);

    @TempDir private Path screenDir;

    private InProcessMqttGateway gateway;
    private MqttProperties mqttProperties;
    private DeviceSimulator simulator;
    private MqttDoorController door;
    private MqttMessageRouter router;
    private DeviceCommandService commandService;
    private DeviceMapper deviceMapper;
    private Device device;

    @BeforeEach
    void setUp() {
        gateway = new InProcessMqttGateway();

        mqttProperties = new MqttProperties();
        mqttProperties.setQos(1);

        SimulatorProperties simProps = new SimulatorProperties();
        simProps.setEnabled(true);
        simProps.setDeviceCode(DEVICE_CODE);
        simProps.setSecret(SECRET);
        simProps.setFailRate(0.0);
        simProps.setScreenDir(screenDir.toString());

        commandService = mock(DeviceCommandService.class);
        deviceMapper = mock(DeviceMapper.class);

        device = new Device();
        device.setId(1L);
        device.setDeviceCode(DEVICE_CODE);
        device.setRoomId(1L);
        device.setSecret(SECRET);
        device.setOnline(1);
        when(deviceMapper.findByCode(DEVICE_CODE)).thenReturn(device);

        simulator = new DeviceSimulator(simProps, mqttProperties, gateway, objectMapper, clock);
        door = new MqttDoorController(gateway, mqttProperties, objectMapper, clock);
        router = new MqttMessageRouter(gateway, mqttProperties, deviceMapper, commandService,
                objectMapper, clock);

        // 先让后端订阅 ack，再启动模拟器订阅 cmd
        router.subscribe();
        simulator.start();
    }

    private DeviceCommand command(String msgId, Long reservationId, LocalDateTime expiresAt) {
        DeviceCommand c = new DeviceCommand();
        c.setMsgId(msgId);
        c.setDeviceId(1L);
        c.setReservationId(reservationId);
        c.setCmdType(DeviceCommand.Type.UNLOCK.name());
        c.setPayload("reservation=" + reservationId + ";end=" + T0.plusMinutes(5).format(ISO)
                + ";reason=FIRST_CHECKIN;pulseMs=3000");
        c.setIssuedAt(T0);
        c.setExpiresAt(expiresAt);
        return c;
    }

    private void snapshot(Long reservationId) {
        String payload = reservationId == null ? "status=FREE" :
                "reservation=" + reservationId + ";status=CHECKED_IN;endsAt=" + T0.plusMinutes(5).format(ISO);
        snapshot(reservationId, payload);
    }

    private void snapshot(Long reservationId, String payload) {
        MqttEnvelope snapshot = new MqttEnvelope();
        snapshot.setV(1);
        snapshot.setMsgId(java.util.UUID.randomUUID().toString());
        snapshot.setType("DISPLAY");
        snapshot.setDeviceCode(DEVICE_CODE);
        snapshot.setReservationId(reservationId);
        snapshot.setIssuedAt(T0.format(ISO));
        snapshot.setExpiresAt(T0.plusMinutes(10).format(ISO));
        snapshot.setPayload(payload);
        snapshot.setHmac(snapshot.sign(SECRET));
        gateway.publish(MqttTopics.snapshot(DEVICE_CODE), toJson(snapshot), 1, true);
    }

    private void assertAckSettled(String msgId, DeviceCommand.Status expected) {
        verify(commandService).ackFromDevice(eq(msgId), eq(expected), anyString(), eq(device.getId()));
    }

    // ====================================================================

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("模拟屏幕收到签到码后在控制台明确显示")
    void checkinCodeAppearsInSimulatorConsole(CapturedOutput output) throws IOException {
        snapshot(null);
        assertFalse(output.getOut().contains("签到码="));

        String deadline = T0.plusMinutes(5).format(ISO);
        snapshot(42L, "reservation=42;status=APPROVED;endsAt=" + T0.plusMinutes(15).format(ISO)
                + ";checkinDeadline=" + deadline + ";code=0482");

        assertTrue(output.getOut().contains("[SCREEN] 模拟设备=" + DEVICE_CODE
                + " 预约编号=42 签到码=0482 签到截止=" + deadline));
        assertTrue(Files.readString(screenDir.resolve("screen.txt")).contains(";code=0482"));
    }

    @Test
    @DisplayName("正常链路：发布开锁 → 模拟器执行 → 回执 OK → 后端结算 ACKED")
    void happyPath() {
        snapshot(42L);
        DeviceCommand cmd = command("msg-1", 42L, T0.plusSeconds(30));

        DispatchResult result = door.dispatch(device, cmd);

        assertEquals(DispatchResult.SENT, result, "发布成功只代表已送达 Broker，不代表已开锁");
        assertAckSettled("msg-1", DeviceCommand.Status.ACKED);
    }

    @Test
    @DisplayName("到达有效期的开锁指令不发布")
    void expiredCommandIsNotPublished() {
        DeviceCommand cmd = command("msg-old", 42L, T0.plusNanos(900_000_000));

        assertEquals(DispatchResult.FAILED, door.dispatch(device, cmd));
        verify(commandService, never()).ackFromDevice(eq("msg-old"), any(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1})
    @DisplayName("已发布的预约指令在截止前有效，截止时和截止后均过期")
    void deliveredAtReservationBoundary(int secondsFromEnd) {
        snapshot(42L);
        LocalDateTime end = T0.plusMinutes(5);
        DeviceCommand cmd = command("msg-boundary", 42L, end);
        MqttGateway transport = mock(MqttGateway.class);
        when(transport.isReady()).thenReturn(true);
        MqttDoorController sender = new MqttDoorController(transport, mqttProperties, objectMapper, clock);
        assertEquals(DispatchResult.SENT, sender.dispatch(device, cmd));
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        String topic = MqttTopics.cmd(DEVICE_CODE);
        verify(transport).publish(eq(topic), json.capture(), eq(1), eq(false));

        clock.set(end.plusSeconds(secondsFromEnd));
        gateway.publish(topic, json.getValue(), 1, false);

        if (secondsFromEnd < 0) {
            verify(commandService).ackFromDevice("msg-boundary", DeviceCommand.Status.ACKED, "OK", 1L);
        } else {
            verify(commandService).ackFromDevice("msg-boundary", DeviceCommand.Status.FAILED, "ERR_EXPIRED", 1L);
        }
    }

    @Test
    @DisplayName("AC-16 重放同一条指令：第二次被去重表挡住，回 ERR_DUP")
    void replayIsRejected() {
        snapshot(42L);
        DeviceCommand cmd = command("msg-dup", 42L, T0.plusSeconds(30));

        door.dispatch(device, cmd);
        door.dispatch(device, cmd);

        // 第一次 ACKED，第二次 ERR_DUP
        verify(commandService).ackFromDevice(eq("msg-dup"), eq(DeviceCommand.Status.ACKED), eq("OK"), any());
        verify(commandService).ackFromDevice(eq("msg-dup"), eq(DeviceCommand.Status.FAILED), eq("ERR_DUP"), any());
    }

    @Test
    @DisplayName("AC-26 篡改 HMAC：设备丢弃并回 ERR_HMAC，绝不执行")
    void tamperedHmacIsRejected() {
        // 直接用网关发一条签名错误的指令，模拟攻击者
        MqttEnvelope forged = new MqttEnvelope();
        forged.setV(1);
        forged.setMsgId("msg-forged");
        forged.setType("UNLOCK");
        forged.setDeviceCode(DEVICE_CODE);
        forged.setReservationId(42L);
        forged.setIssuedAt(T0.toString());
        forged.setExpiresAt(T0.plusSeconds(30).toString());
        forged.setPayload("reservation=42;pulseMs=3000");
        forged.setHmac("deadbeef");
        gateway.publish(MqttTopics.cmd(DEVICE_CODE), toJson(forged), 1, false);

        assertAckSettled("msg-forged", DeviceCommand.Status.FAILED);
        verify(commandService, never()).ackFromDevice(eq("msg-forged"), eq(DeviceCommand.Status.ACKED), anyString(), any());
    }

    @Test
    @DisplayName("AC-27 跨预约指令：屏幕显示 A，收到 B 的开锁指令则拒绝执行")
    void boundToDisplayedReservation() {
        snapshot(42L);
        door.dispatch(device, command("msg-cross", 99L, T0.plusSeconds(30)));

        verify(commandService).ackFromDevice("msg-cross", DeviceCommand.Status.FAILED, "ERR_BIND", 1L);
    }

    @Test
    @DisplayName("普通开锁要求当前绑定，FREE 快照清除已有绑定")
    void currentBindingIsRequired() {
        door.dispatch(device, command("msg-unbound", 42L, T0.plusSeconds(30)));
        verify(commandService).ackFromDevice("msg-unbound", DeviceCommand.Status.FAILED, "ERR_BIND", 1L);

        snapshot(42L);
        snapshot(null);
        door.dispatch(device, command("msg-free", 42L, T0.plusSeconds(30)));
        verify(commandService).ackFromDevice("msg-free", DeviceCommand.Status.FAILED, "ERR_BIND", 1L);
    }

    @Test
    @DisplayName("无预约时只接受明确的管理员测试开锁")
    void adminTestCanOpenWithoutReservation() throws IOException {
        door.dispatch(device, command("msg-no-reservation", null, T0.plusSeconds(30)));
        verify(commandService).ackFromDevice("msg-no-reservation", DeviceCommand.Status.FAILED, "ERR_BIND", 1L);

        DeviceCommand admin = command("msg-admin", null, T0.plusSeconds(30));
        admin.setPayload("reason=ADMIN_TEST;pulseMs=1000");
        door.dispatch(device, admin);
        verify(commandService).ackFromDevice("msg-admin", DeviceCommand.Status.ACKED, "OK", 1L);
        assertTrue(Files.readString(screenDir.resolve("screen.txt")).contains("[LOCK] PULSE 1000ms"));
    }

    @Test
    @DisplayName("设备离线（Broker 未连接）时不下发，返回 FAILED")
    void offlineBrokerFailsFast() {
        MqttGateway disconnected = new MqttGateway() {
            @Override
            public String mode() {
                return "offline";
            }

            @Override
            public boolean isConnected() {
                return false;
            }

            @Override
            public void publish(String topic, String payload, int qos, boolean retained) {
                throw new IllegalStateException("not connected");
            }

            @Override
            public void subscribe(String topicFilter, int qos, java.util.function.Consumer<String> handler) {
                // no-op
            }
        };
        MqttDoorController offlineDoor = new MqttDoorController(disconnected, mqttProperties, objectMapper, clock);

        assertEquals(DispatchResult.FAILED, offlineDoor.dispatch(device, command("msg-off", 42L, T0.plusSeconds(30))));
        verify(commandService, never()).ackFromDevice(anyString(), any(), anyString(), any());
    }

    @Test
    @DisplayName("BUG-012 陈旧心跳不能把设备重新点亮")
    void staleHeartbeatIsIgnored() {
        MqttEnvelope stale = new MqttEnvelope();
        stale.setV(1);
        stale.setType("HEARTBEAT");
        stale.setDeviceCode(DEVICE_CODE);
        stale.setMsgId("hb-old");
        stale.setIssuedAt(T0.minusHours(2).toString());
        stale.setExpiresAt(T0.minusHours(2).plusSeconds(120).toString());
        stale.setPayload("uptime=1");
        stale.setHmac(stale.sign(SECRET));
        gateway.publish(MqttTopics.heartbeat(DEVICE_CODE), toJson(stale), 0, false);

        verify(deviceMapper, never()).touchHeartbeat(anyString(), any());
    }

    @Test
    @DisplayName("BUG-012 不支持的协议版本被拒绝")
    void unsupportedVersionIsRejected() {
        MqttEnvelope bad = new MqttEnvelope();
        bad.setV(99);
        bad.setType("HEARTBEAT");
        bad.setDeviceCode(DEVICE_CODE);
        bad.setMsgId("hb-v99");
        bad.setIssuedAt(T0.toString());
        bad.setExpiresAt(T0.plusSeconds(120).toString());
        bad.setPayload("uptime=1");
        bad.setHmac(bad.sign(SECRET));
        gateway.publish(MqttTopics.heartbeat(DEVICE_CODE), toJson(bad), 0, false);

        verify(deviceMapper, never()).touchHeartbeat(anyString(), any());
    }

    @Test
    @DisplayName("BUG-012 消息类型不符（把 cmd 当 ack）被拒绝")
    void wrongTypeIsRejected() {
        MqttEnvelope wrong = new MqttEnvelope();
        wrong.setV(1);
        wrong.setType("CMD");
        wrong.setDeviceCode(DEVICE_CODE);
        wrong.setMsgId("msg-1");
        wrong.setIssuedAt(T0.toString());
        wrong.setExpiresAt(T0.plusSeconds(120).toString());
        wrong.setPayload("resultCode=OK");
        wrong.setHmac(wrong.sign(SECRET));
        gateway.publish(MqttTopics.ack(DEVICE_CODE), toJson(wrong), 1, false);

        verify(commandService, never()).ackFromDevice(anyString(), any(), anyString(), any());
    }

    @Test
    @DisplayName("心跳：模拟器发出的心跳能让后端更新在线时间")
    void heartbeatUpdatesDevice() {
        simulator.heartbeat();

        verify(deviceMapper).touchHeartbeat(eq(DEVICE_CODE), eq(T0));
    }

    @Test
    @DisplayName("伪造的回执不会把指令改成 ACKED")
    void forgedAckIsIgnored() {
        MqttEnvelope forged = new MqttEnvelope();
        forged.setV(1);
        forged.setMsgId("msg-1");
        forged.setType("ACK");
        forged.setDeviceCode(DEVICE_CODE);
        forged.setPayload("resultCode=OK");
        forged.setHmac("deadbeef");
        gateway.publish(MqttTopics.ack(DEVICE_CODE), toJson(forged), 1, false);

        verify(commandService, never()).ackFromDevice(eq("msg-1"), eq(DeviceCommand.Status.ACKED), anyString(), any());
    }

    private String toJson(MqttEnvelope envelope) {
        try {
            return objectMapper.writeValueAsString(envelope);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
