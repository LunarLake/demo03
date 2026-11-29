package com.wyc.demo03.integration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.entity.AccessLog;
import com.wyc.demo03.entity.CheckinCode;
import com.wyc.demo03.entity.DeviceCommand;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.AccessLogMapper;
import com.wyc.demo03.mapper.CheckinCodeMapper;
import com.wyc.demo03.mapper.DeviceCommandMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.service.AccessService;
import com.wyc.demo03.service.DeviceCommandService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.UserService;
import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 签到→开门→再次开门的真库链路。
 *
 * <p>这一段必须在真库上验：它横跨预约状态、签到记录、设备指令、开门日志四张表，
 * 任何一处唯一键或时间窗写错，表现都是"人站在门口打不开"。
 */
@org.springframework.test.context.ActiveProfiles({"local", "test"})
@SpringBootTest
@Transactional
@Import(AccessFlowIntegrationTest.ClockOverride.class)
class AccessFlowIntegrationTest {

    @TestConfiguration
    static class ClockOverride {
        @Bean
        @Primary
        MutableClock testClock() {
            return MutableClock.at(LocalDateTime.now());
        }
    }

    @Autowired private MutableClock clock;
    @Autowired private ReservationService reservationService;
    @Autowired private AccessService accessService;
    @Autowired private DeviceCommandService deviceCommandService;
    @Autowired private ReservationMapper reservationMapper;
    @Autowired private CheckinCodeMapper checkinCodeMapper;
    @Autowired private DeviceCommandMapper deviceCommandMapper;
    @Autowired private AccessLogMapper accessLogMapper;
    @Autowired private UserService userService;

    private User student;

    @BeforeEach
    void setUp() {
        clock.set(LocalDateTime.now());
        student = userService.lambdaQuery().eq(User::getUsername, "student01").one();
        assertNotNull(student);
    }

    /** 造一笔"此刻开始"的已通过预约 + 签到码。 */
    private Reservation insertApprovedNow() {
        LocalDateTime start = LocalDateTime.now(clock).withSecond(0).withNano(0);
        Reservation r = new Reservation();
        r.setUserId(student.getId());
        r.setRoomId(1L);
        r.setStartTime(start);
        r.setEndTime(start.plusHours(1));
        r.setAttendeeCount(2);
        r.setReservationStatus(ReservationStatus.APPROVED.code());
        reservationMapper.insert(r);

        CheckinCode code = new CheckinCode();
        code.setReservationId(r.getId());
        code.setCode("4321");
        code.setIssuedAt(LocalDateTime.now());
        checkinCodeMapper.insert(code);
        return r;
    }

    private List<AccessLog> logs(Long reservationId) {
        return accessLogMapper.findByReservationId(reservationId);
    }

    private List<DeviceCommand> commands(Long reservationId) {
        return deviceCommandMapper.selectList(new LambdaQueryWrapper<DeviceCommand>()
                .eq(DeviceCommand::getReservationId, reservationId));
    }

    // ====================================================================

    @Test
    @DisplayName("签到成功后记录模拟开锁和服务端授权")
    void checkInTriggersUnlock() {
        Reservation r = insertApprovedNow();

        String result = reservationService.checkIn(r.getId(), student.getId(), "4321", "127.0.0.1");
        assertEquals("success", result, "签到本身只落库，不含门禁语义");

        // 控制器在事务提交后才做这一步（BUG-004）；这里模拟同样的编排
        var unlock = accessService.openAfterCheckIn(r.getId(), student.getId(), "127.0.0.1");
        assertTrue(unlock.granted(), "签到后应授权开门");
        assertEquals("SIMULATED", unlock.commandStatus());
        assertFalse(unlock.acknowledged());

        List<DeviceCommand> cmds = accessService.recentCommands(r.getId());
        assertEquals(1, cmds.size(), "签到应只下发一条开锁指令");
        assertEquals("SIMULATED", cmds.get(0).getStatus());
        assertEquals("LOG_SIMULATED", cmds.get(0).getResultCode());
        assertNull(cmds.get(0).getAckedAt());
        assertEquals("UNLOCK", cmds.get(0).getCmdType());
        assertNotNull(cmds.get(0).getExpiresAt(), "一次性指令必须有有效期");

        List<AccessLog> accessLogs = logs(r.getId());
        assertEquals(1, accessLogs.size());
        assertEquals(1, accessLogs.get(0).getGranted());
        assertEquals(cmds.get(0).getId(), accessLogs.get(0).getCommandId());
        assertEquals("127.0.0.1", accessLogs.get(0).getIp(), "BUG-014 开门日志必须落请求 IP");
    }

    @Test
    @DisplayName("未签到就想开门 → 拒绝并留痕，不下发指令")
    void cannotOpenBeforeCheckIn() {
        Reservation r = insertApprovedNow();

        AccessService.UnlockResult result = accessService.reopen(r.getId(), student.getId(), "127.0.0.1");

        assertFalse(result.granted());
        assertEquals("STATUS_INVALID", result.denyReason());
        assertTrue(commands(r.getId()).isEmpty(), "被拒时不应产生指令");

        List<AccessLog> accessLogs = logs(r.getId());
        assertEquals(1, accessLogs.size());
        assertEquals(0, accessLogs.get(0).getGranted());
        assertEquals("STATUS_INVALID", accessLogs.get(0).getDenyReason());
        assertEquals("127.0.0.1", accessLogs.get(0).getIp(), "拒绝记录同样要落 IP");
    }

    @Test
    @DisplayName("已签到后可再次开门：每次一条指令、一条记录")
    void canReopenAfterCheckIn() {
        Reservation r = insertApprovedNow();
        reservationService.checkIn(r.getId(), student.getId(), "4321", "127.0.0.1");
        accessService.openAfterCheckIn(r.getId(), student.getId(), "127.0.0.1");

        AccessService.UnlockResult again = accessService.reopen(r.getId(), student.getId(), "127.0.0.1");

        assertTrue(again.granted(), "已签到且在有效期内，应允许再次开门");
        assertEquals(2, commands(r.getId()).size(), "首次开锁 + 再次开门各一条指令");
        assertEquals(2, logs(r.getId()).size(), "每次开门都要留记录");
    }

    @Test
    @DisplayName("别人不能替你开门")
    void otherUserCannotOpen() {
        Reservation r = insertApprovedNow();
        reservationService.checkIn(r.getId(), student.getId(), "4321", "127.0.0.1");
        accessService.openAfterCheckIn(r.getId(), student.getId(), "127.0.0.1");

        Long otherUserId = userService.lambdaQuery().eq(User::getUsername, "student02").one().getId();
        AccessService.UnlockResult result = accessService.reopen(r.getId(), otherUserId, "127.0.0.1");

        assertFalse(result.granted());
        assertEquals("NOT_OWNER", result.denyReason());
        assertEquals(1, commands(r.getId()).size(), "拒绝不应新增指令");
    }

    @Test
    @DisplayName("过期指令被置 EXPIRED，不会被迟到的回执改成 ACKED")
    void expiredCommandIsNotReplayable() {
        LocalDateTime end = LocalDateTime.now(clock).withNano(500_000_000);
        DeviceCommand cmd = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30, end);
        assertEquals("PENDING", cmd.getStatus());
        assertEquals(end.withNano(0), deviceCommandService.findByMsgId(cmd.getMsgId()).getExpiresAt());
        assertFalse(deviceCommandService.markSent(cmd.getMsgId()), "结束边界上的指令不可投递");

        int expired = deviceCommandService.expireOverdue(cmd.getExpiresAt());
        assertTrue(expired >= 1);
        assertEquals("EXPIRED", deviceCommandService.findByMsgId(cmd.getMsgId()).getStatus());

        assertFalse(deviceCommandService.ack(cmd.getMsgId(), DeviceCommand.Status.ACKED, "OK"),
                "已过期/非 SENT 的指令不接受回执");
    }

    @Test
    @DisplayName("截止边界及之后的设备回执只用于排障，扫表顺序不改变结果")
    void lateAckRetainedRegardlessOfSweepOrder() {
        DeviceCommand beforeSweep = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30);
        DeviceCommand afterSweep = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30);
        assertTrue(deviceCommandService.markSent(beforeSweep.getMsgId()));
        assertTrue(deviceCommandService.markSent(afterSweep.getMsgId()));
        clock.set(beforeSweep.getExpiresAt());

        assertEquals("EXPIRED", deviceCommandService.commandOutcome(beforeSweep.getMsgId()).status());
        assertTrue(deviceCommandService.ackFromDevice(beforeSweep.getMsgId(), DeviceCommand.Status.ACKED, "OK", 1L));
        deviceCommandService.expireOverdue(LocalDateTime.now(clock));
        assertTrue(deviceCommandService.ackFromDevice(afterSweep.getMsgId(), DeviceCommand.Status.ACKED, "OK", 1L));

        for (DeviceCommand cmd : List.of(beforeSweep, afterSweep)) {
            assertFalse(deviceCommandService.ackFromDevice(cmd.getMsgId(), DeviceCommand.Status.FAILED, "ERR_DUP", 1L));
            DeviceCommand stored = deviceCommandService.findByMsgId(cmd.getMsgId());
            assertEquals("EXPIRED", stored.getStatus());
            assertEquals("OK", stored.getResultCode());
            assertEquals(cmd.getExpiresAt(), stored.getAckedAt());
        }
    }

    @Test
    @DisplayName("共用派发结算反映即时拒绝、发布失败和等待回执")
    void settlesImmediateRejectionAndPublishFailure() {
        DeviceCommand rejected = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30);
        DeviceCommand failed = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30);
        DeviceCommand waiting = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 30);
        assertTrue(deviceCommandService.markSent(rejected.getMsgId()));
        assertTrue(deviceCommandService.markSent(failed.getMsgId()));
        assertTrue(deviceCommandService.markSent(waiting.getMsgId()));
        assertTrue(deviceCommandService.ackFromDevice(rejected.getMsgId(), DeviceCommand.Status.FAILED, "ERR_BUSY", 1L));

        var rejection = deviceCommandService.settleDispatch(rejected.getMsgId(), DispatchResult.SENT);
        var publishFailure = deviceCommandService.settleDispatch(failed.getMsgId(), DispatchResult.FAILED);
        var noAck = deviceCommandService.settleDispatch(waiting.getMsgId(), DispatchResult.SENT);
        assertEquals("FAILED", rejection.status());
        assertEquals("ERR_BUSY", rejection.resultCode());
        assertEquals("FAILED", publishFailure.status());
        assertEquals("DISPATCH_FAILED", publishFailure.resultCode());
        assertNull(deviceCommandService.findByMsgId(failed.getMsgId()).getAckedAt());
        assertEquals("SENT", noAck.status());
    }

    @Test
    @DisplayName("重复回执只生效一次：QoS1 重复投递不会把状态改两次")
    void ackIsIdempotentByStatus() {
        DeviceCommand cmd = deviceCommandService.issue(1L, null, DeviceCommand.Type.UNLOCK, "{}", 60);

        assertTrue(deviceCommandService.markSent(cmd.getMsgId()), "PENDING → SENT 应成功");
        assertFalse(deviceCommandService.markSent(cmd.getMsgId()), "同一指令只抢占一次");
        assertTrue(deviceCommandService.ack(cmd.getMsgId(), DeviceCommand.Status.ACKED, "OK"));
        assertFalse(deviceCommandService.ack(cmd.getMsgId(), DeviceCommand.Status.ACKED, "OK"),
                "第二次回执应被 status='SENT' 条件挡住");
    }
}
