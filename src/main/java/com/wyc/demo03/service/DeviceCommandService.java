package com.wyc.demo03.service;

import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.entity.DeviceCommand;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 设备指令的持久化与回执。
 *
 * <p>每条开锁指令都是一次性的：入库即生成唯一 {@code msgId}，带 {@code expiresAt}。
 * 设备端按 {@code msgId} 幂等去重、按 {@code expiresAt} 丢弃过期指令 ——
 * 这样 QoS1 的重复投递不会开两次锁，MQTT 保留消息也不会在下一笔预约上"复活"。
 */
public interface DeviceCommandService {

    /**
     * 入库一条待下发指令。
     *
     * @param ttlSeconds 有效期；超过后设备必须丢弃，服务端也会置为 EXPIRED
     */
    DeviceCommand issue(Long deviceId, Long reservationId, DeviceCommand.Type type,
                        String payload, int ttlSeconds);

    /** 入库指令，有效期同时受业务截止时刻约束。 */
    DeviceCommand issue(Long deviceId, Long reservationId, DeviceCommand.Type type,
                        String payload, int ttlSeconds, LocalDateTime deadline);

    /** 仅将仍在有效期内的待投递指令标记为已投递（PENDING → SENT）。 */
    boolean markSent(String msgId);

    /** 有效期内同步结算已发送的指令。 */
    boolean ack(String msgId, DeviceCommand.Status status, String resultCode);

    /**
     * 保留归属设备的首条回执。到期时保留诊断字段，业务状态为 EXPIRED。
     *
     * @return 是否写入回执记录
     */
    boolean ackFromDevice(String msgId, DeviceCommand.Status status, String resultCode, Long deviceId);

    record CommandOutcome(String status, String resultCode) {}

    /** 读取当前有效结果，包括尚未扫表的超时指令。 */
    CommandOutcome commandOutcome(String msgId);

    /** 结算派发结果，并读取设备可能已经返回的回执。 */
    CommandOutcome settleDispatch(String msgId, DispatchResult dispatch);

    List<DeviceCommand> recentByReservation(Long reservationId);

    List<DeviceCommand> recentByDevice(Long deviceId, int limit);

    /** 超时未回执的置为 EXPIRED，返回处理条数。 */
    int expireOverdue(LocalDateTime now);

    /** 按 msgId 查（测试与排障用）。 */
    DeviceCommand findByMsgId(String msgId);
}
