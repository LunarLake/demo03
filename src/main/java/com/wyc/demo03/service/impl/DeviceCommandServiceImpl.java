package com.wyc.demo03.service.impl;

import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.entity.DeviceCommand;
import com.wyc.demo03.mapper.DeviceCommandMapper;
import com.wyc.demo03.service.DeviceCommandService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DeviceCommandServiceImpl implements DeviceCommandService {

    private final DeviceCommandMapper deviceCommandMapper;
    private final Clock clock;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DeviceCommand issue(Long deviceId, Long reservationId, DeviceCommand.Type type,
                               String payload, int ttlSeconds) {
        return issue(deviceId, reservationId, type, payload, ttlSeconds, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DeviceCommand issue(Long deviceId, Long reservationId, DeviceCommand.Type type,
                               String payload, int ttlSeconds, LocalDateTime deadline) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime expiresAt = now.plusSeconds(ttlSeconds);
        if (deadline != null && deadline.isBefore(expiresAt)) {
            expiresAt = deadline;
        }
        DeviceCommand command = new DeviceCommand();
        command.setMsgId(UUID.randomUUID().toString());
        command.setDeviceId(deviceId);
        command.setReservationId(reservationId);
        command.setCmdType(type.name());
        command.setPayload(payload);
        command.setStatus(DeviceCommand.Status.PENDING.name());
        command.setIssuedAt(now.withNano(0));
        // 同样截到秒：DATETIME 无小数位，四舍五入会让有效期比预期晚 1 秒
        command.setExpiresAt(expiresAt.withNano(0));
        command.setRetryCount(0);
        deviceCommandMapper.insert(command);
        return command;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean markSent(String msgId) {
        return deviceCommandMapper.markSent(msgId, LocalDateTime.now(clock).withNano(0)) == 1;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean ack(String msgId, DeviceCommand.Status status, String resultCode) {
        return deviceCommandMapper.ack(msgId, status.name(), resultCode,
                LocalDateTime.now(clock).withNano(0)) == 1;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean ackFromDevice(String msgId, DeviceCommand.Status status, String resultCode, Long deviceId) {
        return deviceCommandMapper.ackFromDevice(msgId, status.name(), resultCode,
                LocalDateTime.now(clock).withNano(0), deviceId) == 1;
    }

    @Override
    public CommandOutcome commandOutcome(String msgId) {
        DeviceCommand command = findByMsgId(msgId);
        if (command == null) {
            return new CommandOutcome("FAILED", null);
        }
        String status = command.getStatus();
        if (("PENDING".equals(status) || "SENT".equals(status)) && command.isExpired(LocalDateTime.now(clock))) {
            return new CommandOutcome("EXPIRED", "PENDING".equals(status) ? "NOT_SENT" : null);
        }
        return new CommandOutcome(status, command.getResultCode());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CommandOutcome settleDispatch(String msgId, DispatchResult dispatch) {
        switch (dispatch) {
            case ACKED -> ack(msgId, DeviceCommand.Status.ACKED, "OK");
            case SIMULATED -> deviceCommandMapper.ack(msgId, dispatch.name(), "LOG_SIMULATED",
                    LocalDateTime.now(clock).withNano(0));
            case FAILED -> ack(msgId, DeviceCommand.Status.FAILED, "DISPATCH_FAILED");
            case SENT -> { /* 设备回执可能已到达，下方读取实际结果。 */ }
        }
        return commandOutcome(msgId);
    }

    @Override
    public List<DeviceCommand> recentByReservation(Long reservationId) {
        return deviceCommandMapper.findByReservationId(reservationId, LocalDateTime.now(clock).withNano(0));
    }

    @Override
    public List<DeviceCommand> recentByDevice(Long deviceId, int limit) {
        return deviceCommandMapper.findRecentByDevice(deviceId, limit, LocalDateTime.now(clock).withNano(0));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int expireOverdue(LocalDateTime now) {
        return deviceCommandMapper.expireOverdue(now.withNano(0));
    }

    @Override
    public DeviceCommand findByMsgId(String msgId) {
        return deviceCommandMapper.findByMsgId(msgId);
    }
}
