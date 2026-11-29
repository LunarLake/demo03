package com.wyc.demo03.task;

import com.wyc.demo03.device.DeviceNotifier;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.service.CreditService;
import com.wyc.demo03.service.DeviceCommandService;
import com.wyc.demo03.service.ReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;

/**
 * 预约状态收敛（每 60 秒一次，文档 3.2.4）。
 *
 * <p>收敛步骤依次执行，各阶段独立记录失败：
 * <ol>
 *   <li>待审批到了开始时刻仍未处理 → 超时释放</li>
 *   <li>已通过但签到截止（开始后 5 分钟）仍未签到 → 超时释放</li>
 *   <li>到达结束时刻 → 已结束</li>
 *   <li>结束前 5 分钟 → 登记并下发提醒</li>
 *   <li>全量补发屏幕快照，恢复丢失或过期的快照</li>
 *   <li>结算过期的开门指令</li>
 * </ol>
 *
 * <p>扫描存在最多一个周期（约 60 秒）的正常延迟。因此<b>授权判定不依赖定时任务是否已跑</b>：
 * 签到与开门都用当前时间直接校验窗口，状态只是"展示用的事实"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationScheduler {

    private final ReservationService reservationService;
    private final CreditService creditService;
    private final DeviceCommandService deviceCommandService;
    private final DeviceNotifier deviceNotifier;
    private final Clock clock;

    @Scheduled(fixedDelay = 60_000)
    public void converge() {
        LocalDateTime now = LocalDateTime.now(clock);
        int pending = runStage("待审批释放", () -> reservationService.releasePendingStarted(now), 0);
        int noShow = runStage("爽约释放", () -> reservationService.releaseNoShow(now), 0);
        int finished = runStage("到期结束", () -> reservationService.finishExpired(now), 0);
        List<Reservation> reminded = runStage("登记结束提醒", () -> reservationService.remindEnding(now), List.of());
        int pushed = runStage("下发结束提醒", () -> pushReminders(reminded), 0);
        runStage("全量刷新屏幕", () -> {
            deviceNotifier.refreshAll();
            return null;
        }, null);
        int expired = runStage("指令过期", () -> deviceCommandService.expireOverdue(now), 0);

        if (pending > 0 || noShow > 0 || finished > 0 || !reminded.isEmpty() || expired > 0) {
            log.info("预约状态收敛：待审批释放 {}，爽约释放 {}，到期结束 {}，提醒 {}（已下发 {}），指令过期 {}",
                    pending, noShow, finished, reminded.size(), pushed, expired);
        }
    }

    private <T> T runStage(String stage, Supplier<T> action, T fallback) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            log.error("预约状态收敛阶段失败：{}", stage, e);
            return fallback;
        }
    }

    /**
     * 结束前提醒下发到设备。
     *
     * <p>提醒是"锦上添花"，某一台下发失败不能影响其它台，也不能让整轮收敛失败 ——
     * 因此逐条 try/catch，失败只记 warn。
     */
    private int pushReminders(List<Reservation> reservations) {
        int pushed = 0;
        for (Reservation r : reservations) {
            try {
                if (deviceNotifier.remind(r)) {
                    pushed++;
                }
            } catch (RuntimeException e) {
                log.warn("结束提醒下发失败：reservation={}", r.getId(), e);
            }
        }
        return pushed;
    }

    /**
     * 每日 03:10 给"30 日内无爽约"的用户加 5 分。
     *
     * <p>单独一个调度而不是塞进每分钟的收敛：加分是低频动作，
     * 每分钟扫一遍全体用户没有意义。幂等由信用流水自身保证（30 天内已有加分则跳过）。
     */
    @Scheduled(cron = "0 10 3 * * *")
    public void awardCleanRecords() {
        try {
            int awarded = creditService.awardCleanRecord(LocalDateTime.now(clock));
            if (awarded > 0) {
                log.info("30 日无爽约加分：{} 人", awarded);
            }
        } catch (RuntimeException e) {
            log.error("30 日无爽约加分失败，明日重试", e);
        }
    }
}
