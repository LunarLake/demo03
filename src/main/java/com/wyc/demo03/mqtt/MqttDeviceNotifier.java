package com.wyc.demo03.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wyc.demo03.config.DoorProperties;
import com.wyc.demo03.config.MqttProperties;
import com.wyc.demo03.device.DeviceNotifier;
import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.device.DoorController;
import com.wyc.demo03.device.ScreenPayloadBuilder;
import com.wyc.demo03.entity.Device;
import com.wyc.demo03.entity.DeviceCommand;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.mapper.DeviceMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.service.DeviceCommandService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * MQTT 版设备通知：发布 retained 屏幕快照 + 下发结束提醒。
 *
 * <p>{@code app.door.mode=mqtt} 时生效。
 *
 * <p>快照用 <b>retained</b>：设备掉电重连后 Broker 会立刻补发最后一条快照，
 * 屏幕不会停在旧内容上（计划 6.3 的"重连校验快照"）。指令则**绝不能** retained，
 * 否则重连时会把过期的开锁指令重放一次。
 *
 * <h3>屏幕状态按房间当前时刻重算（BUG-002）</h3>
 * 旧实现是"哪笔预约触发了事件就推哪笔"，于是批准三天后的预约会立刻改写屏幕绑定，
 * 正在使用房间的人再次开门被设备以 {@code ERR_BIND} 拒绝，未来预约的码也提前上屏。
 * 现在只接受 {@code roomId}，用 {@link ReservationMapper#findCurrentForRoom} 取
 * {@code now ∈ [start, end)} 的那笔；没有就是 {@code FREE}。
 *
 * <p>每两秒检查一次窗口变化。每分钟及 MQTT 重连后仍全量补发，恢复丢失或过期的 retained 快照。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.door", name = "mode", havingValue = "mqtt")
public class MqttDeviceNotifier implements DeviceNotifier {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final Pattern REMAIN_FIELD = Pattern.compile(";remain=[^;]*");

    private final DeviceMapper deviceMapper;
    private final ReservationMapper reservationMapper;
    private final DeviceCommandService deviceCommandService;
    private final DoorController doorController;
    private final MqttGateway gateway;
    private final MqttProperties mqttProperties;
    private final DoorProperties doorProperties;
    private final ScreenPayloadBuilder screenPayloadBuilder;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Map<String, String> publishedScreenStates = new HashMap<>();

    // 保留应用的默认调度器，屏幕检查单独排程，避免等预约扫描结束。
    @Bean(defaultCandidate = false)
    static ThreadPoolTaskScheduler screenSnapshotScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("screen-snapshot-");
        return scheduler;
    }

    // ====================================================================
    // 屏幕快照
    // ====================================================================
    @Override
    public void refresh(Long roomId) {
        if (roomId == null) {
            return;
        }
        Device device = deviceMapper.findByRoomId(roomId);
        if (device == null) {
            log.debug("房间 {} 未配置设备，跳过屏幕同步", roomId);
            return;
        }
        refreshScreen(device, true);
    }

    @Override
    public void refreshAll() {
        refreshBoundDevices(true);
    }

    @Scheduled(scheduler = "screenSnapshotScheduler",
            fixedDelayString = "${app.mqtt.screen-refresh-interval-ms:2000}",
            initialDelayString = "${app.mqtt.screen-refresh-interval-ms:2000}")
    public void refreshChangedScreens() {
        refreshBoundDevices(false);
    }

    private void refreshBoundDevices(boolean force) {
        if (!gateway.isConnected()) {
            return;
        }
        for (Device device : deviceMapper.findBound()) {
            try {
                refreshScreen(device, force);
            } catch (RuntimeException e) {
                log.warn("屏幕刷新失败：device={}", device.getDeviceCode(), e);
            }
        }
    }

    // 窗口检查、业务触发和重连补发共用一条发布路径，按重算顺序更新快照和缓存。
    private synchronized void refreshScreen(Device device, boolean force) {
        LocalDateTime now = LocalDateTime.now(clock);
        Reservation current = reservationMapper.findCurrentForRoom(device.getRoomId(), now);
        String payload = current == null
                ? screenPayloadBuilder.freeWithNext(reservationMapper.findNextForRoom(device.getRoomId(), now,
                        now.toLocalDate().plusDays(1).atStartOfDay()))
                : screenPayloadBuilder.build(current, now);
        String deviceCode = device.getDeviceCode();
        // OLED 在本地递减剩余时间，倒计时的变化无需单独发布。
        String screenState = REMAIN_FIELD.matcher(payload).replaceFirst("");
        if (!force && screenState.equals(publishedScreenStates.get(deviceCode))) {
            return;
        }

        MqttEnvelope envelope = baseEnvelope("DISPLAY", deviceCode);
        envelope.setReservationId(current == null ? null : current.getId());
        envelope.setPayload(payload);
        if (publishSnapshot(device, envelope)) {
            publishedScreenStates.put(deviceCode, screenState);
        } else {
            publishedScreenStates.remove(deviceCode);
        }
    }

    // ====================================================================
    // 结束提醒
    // ====================================================================
    @Override
    public boolean remind(Reservation reservation) {
        Device device = resolve(reservation);
        if (device == null || !gateway.isConnected()) {
            return false;
        }
        DeviceCommand command = deviceCommandService.issue(device.getId(), reservation.getId(),
                DeviceCommand.Type.REMIND,
                "reservation=" + reservation.getId()
                        + ";endsAt=" + reservation.getEndTime().format(ISO),
                doorProperties.getTtlSeconds());
        deviceCommandService.markSent(command.getMsgId());
        DispatchResult result = doorController.dispatch(device, command);
        if (result == DispatchResult.ACKED) {
            deviceCommandService.ack(command.getMsgId(), DeviceCommand.Status.ACKED, "OK");
            return true;
        }
        return result == DispatchResult.SENT;
    }

    // ====================================================================

    private Device resolve(Reservation reservation) {
        if (reservation == null || reservation.getRoomId() == null) {
            return null;
        }
        Device device = deviceMapper.findByRoomId(reservation.getRoomId());
        if (device == null) {
            log.debug("房间 {} 未配置设备，跳过结束提醒", reservation.getRoomId());
        }
        return device;
    }

    private MqttEnvelope baseEnvelope(String type, String deviceCode) {
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        MqttEnvelope envelope = new MqttEnvelope();
        envelope.setV(MqttEnvelope.VERSION);
        envelope.setMsgId(java.util.UUID.randomUUID().toString());
        envelope.setType(type);
        envelope.setDeviceCode(deviceCode);
        envelope.setIssuedAt(now.format(ISO));
        // 快照是状态，不是授权，给一个较短有效期即可；每分钟都会重发，retained 上始终是新的
        envelope.setExpiresAt(now.plusSeconds(600).format(ISO));
        return envelope;
    }

    private boolean publishSnapshot(Device device, MqttEnvelope envelope) {
        String topic = MqttTopics.snapshot(device.getDeviceCode());
        String secret = device.getSecret();
        if (secret == null || secret.isBlank()) {
            log.warn("设备密钥为空，跳过屏幕快照：topic={}", topic);
            return false;
        }
        try {
            envelope.setHmac(envelope.sign(secret));
            gateway.publish(topic, objectMapper.writeValueAsString(envelope), mqttProperties.getQos(), true);
            return true;
        } catch (Exception e) {
            log.warn("屏幕快照发布失败：topic={}", topic, e);
            return false;
        }
    }
}
