package com.wyc.demo03.integration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.entity.AuditLog;
import com.wyc.demo03.entity.CreditAccount;
import com.wyc.demo03.entity.CreditLog;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.AppealMapper;
import com.wyc.demo03.mapper.AuditLogMapper;
import com.wyc.demo03.mapper.CreditAccountMapper;
import com.wyc.demo03.mapper.CreditLogMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.service.AppealService;
import com.wyc.demo03.service.CreditService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用独立事务验证账本与账户缓存，并显式清理已提交的测试数据。 */
@org.springframework.test.context.ActiveProfiles({"local", "test"})
@SpringBootTest
class CreditConcurrencyTest {

    private static final int ROUNDS = 5;
    // 奖励并发和边界用例使用远期查询下界，避免把现有预约当成测试候选。
    private static final LocalDateTime AWARD_AT = LocalDateTime.of(2099, 1, 31, 12, 0);

    @Autowired private CreditService creditService;
    @Autowired private CreditLogMapper creditLogMapper;
    @Autowired private CreditAccountMapper creditAccountMapper;
    @Autowired private UserService userService;
    @Autowired private ReservationService reservationService;
    @Autowired private ReservationMapper reservationMapper;
    @Autowired private AppealService appealService;
    @Autowired private AppealMapper appealMapper;
    @Autowired private AuditLogMapper auditLogMapper;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private Clock clock;

    private final List<Long> reservationIds = new ArrayList<>();
    private Long userId;
    private Long adminId;
    private Long appealId;

    @BeforeEach
    void setUp() {
        userId = userService.lambdaQuery().eq(User::getUsername, "student03").one().getId();
        adminId = userService.lambdaQuery().eq(User::getUsername, "admin01").one().getId();
        reset();
    }

    @AfterEach
    void tearDown() {
        if (appealId != null) {
            auditLogMapper.delete(new LambdaQueryWrapper<AuditLog>()
                    .eq(AuditLog::getTargetType, "APPEAL").eq(AuditLog::getTargetId, appealId));
            appealMapper.deleteById(appealId);
        }
        if (!reservationIds.isEmpty()) {
            auditLogMapper.delete(new LambdaQueryWrapper<AuditLog>()
                    .eq(AuditLog::getTargetType, "RESERVATION").in(AuditLog::getTargetId, reservationIds));
            reservationMapper.delete(new LambdaQueryWrapper<Reservation>().in(Reservation::getId, reservationIds));
        }
        reset();
    }

    private void reset() {
        creditLogMapper.delete(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, userId));
        CreditAccount account = creditAccountMapper.selectById(userId);
        if (account != null) {
            account.setScore(100);
            account.setUpdatedAt(LocalDateTime.now(clock));
            creditAccountMapper.updateById(account);
        }
    }

    @Test
    @DisplayName("两个独立事务同步调整同一用户：缓存必须等于账本夹取值")
    void concurrentAdjustKeepsCacheConsistentWithLedger() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            reset();

            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(2);
            long baseReservation = 9_000_000L + round * 10L;

            Thread noShow = new Thread(() -> {
                await(start);
                try {
                    creditService.adjust(userId, CreditLog.Reason.NO_SHOW, null,
                            baseReservation, null, "TEST", "并发用例");
                } finally {
                    done.countDown();
                }
            }, "credit-a");
            Thread violation = new Thread(() -> {
                await(start);
                try {
                    creditService.adjust(userId, CreditLog.Reason.VIOLATION, null,
                            baseReservation + 1, null, "TEST", "并发用例");
                } finally {
                    done.countDown();
                }
            }, "credit-b");

            noShow.start();
            violation.start();
            start.countDown();
            assertTrue(done.await(15, TimeUnit.SECONDS), "两个调整事务应在 15 秒内完成");

            int expected = CreditAccount.clamp(CreditAccount.INITIAL_SCORE + creditLogMapper.sumDelta(userId));
            int cached = creditAccountMapper.selectById(userId).getScore();
            assertEquals(expected, cached,
                    "第 " + round + " 轮：缓存分数必须等于账本重算结果，不能被不完整总和覆盖");
            assertEquals(70, expected, "两笔扣分（−10 与 −20）后应为 70");
        }
    }

    @Test
    @DisplayName("两次违规从同一旧快照开始，第二笔仍加倍并重算余额")
    void concurrentViolationsSeePriorDeduction() throws Exception {
        Long firstReservation = insertFinished(LocalDateTime.now(clock));
        Long secondReservation = insertFinished(LocalDateTime.now(clock));

        runWithOldSnapshots(() -> markViolation(firstReservation), () -> markViolation(secondReservation));

        assertEquals(List.of(-40, -20), logsFor(CreditLog.Reason.VIOLATION).stream()
                .map(CreditLog::getDelta).sorted().toList());
        assertEquals(1, logsFor(CreditLog.Reason.REPEAT_DOUBLE).size());
        assertScoreMatchesLedger(40);
    }

    @Test
    @DisplayName("违规扣分与申诉对冲从同一旧快照开始，余额包含两笔变动")
    void concurrentDeductionAndAppealRestoreUseCurrentLedger() throws Exception {
        Long reservation = insertFinished(LocalDateTime.now(clock));
        assertTrue(creditService.adjust(userId, CreditLog.Reason.NO_SHOW, null,
                reservation, null, "SYSTEM", "申诉原始扣分"));
        CreditLog deduction = logsFor(CreditLog.Reason.NO_SHOW).get(0);
        appealId = appealService.submit(userId, Appeal.TargetType.CREDIT, deduction.getId(), "申请复核", null).getId();
        Long reviewerId = userService.lambdaQuery().eq(User::getUsername, "admin02").one().getId();

        assertEquals(List.of(true, true), runWithOldSnapshots(() -> markViolation(reservation),
                () -> appealService.decide(appealId, reviewerId, Appeal.Status.REVOKED, "撤销爽约扣分").isDecided()));

        assertEquals(10, logsFor(CreditLog.Reason.APPEAL_REVOKE).get(0).getDelta());
        assertScoreMatchesLedger(80);
    }

    @Test
    @DisplayName("两个发奖事务持有旧快照时，同一用户只发一笔")
    void concurrentCleanAwardWritesOnce() throws Exception {
        insertFinished(AWARD_AT);

        List<Integer> results = runWithOldSnapshots(() -> creditService.awardCleanRecord(AWARD_AT),
                () -> creditService.awardCleanRecord(AWARD_AT));

        assertEquals(List.of(0, 1), results.stream().sorted().toList());
        assertEquals(1, logsFor(CreditLog.Reason.CLEAN_30D).size());
        assertScoreMatchesLedger(100);
    }

    @Test
    @DisplayName("30 日奖励冷却的下界包含整秒，超过一秒才再次发奖")
    void cleanAwardCooldownIncludesBoundarySecond() {
        insertFinished(AWARD_AT);
        assertEquals(1, creditService.awardCleanRecord(AWARD_AT));
        insertFinished(AWARD_AT.plusDays(29));

        LocalDateTime boundary = AWARD_AT.plusDays(30);
        assertEquals(0, creditService.awardCleanRecord(boundary.minusSeconds(1)));
        assertEquals(0, creditService.awardCleanRecord(boundary));
        assertEquals(1, creditService.awardCleanRecord(boundary.plusSeconds(1)));
        assertEquals(2, logsFor(CreditLog.Reason.CLEAN_30D).size());
    }

    @Test
    @DisplayName("奖励事务已建立快照，其后提交的扣分仍阻断奖励")
    void cleanAwardSeesDeductionCommittedAfterSnapshot() {
        LocalDateTime now = LocalDateTime.now(clock);
        Long reservation = insertFinished(now);
        TransactionTemplate deduction = repeatableRead();
        deduction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        repeatableRead().executeWithoutResult(status -> {
            assertEquals(0, creditLogMapper.sumDelta(userId));
            deduction.executeWithoutResult(inner -> markViolation(reservation));
            // 即使其他用户也符合条件，测试事务回滚其奖励。
            status.setRollbackOnly();
            creditService.awardCleanRecord(now);
            assertTrue(logsFor(CreditLog.Reason.CLEAN_30D).isEmpty());
        });

        assertScoreMatchesLedger(80);
    }

    private Long insertFinished(LocalDateTime closedAt) {
        Reservation reservation = new Reservation();
        reservation.setUserId(userId);
        reservation.setRoomId(1L);
        reservation.setStartTime(closedAt.minusHours(1));
        reservation.setEndTime(closedAt);
        reservation.setClosedAt(closedAt);
        reservation.setReservationStatus(ReservationStatus.FINISHED.code());
        reservationMapper.insert(reservation);
        reservationIds.add(reservation.getId());
        return reservation.getId();
    }

    private boolean markViolation(Long reservationId) {
        reservationService.markViolation(reservationId, adminId, "并发违规认定");
        return true;
    }

    private List<CreditLog> logsFor(CreditLog.Reason reason) {
        return creditLogMapper.selectList(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, userId).eq(CreditLog::getReasonCode, reason.name()));
    }

    private void assertScoreMatchesLedger(int expected) {
        assertEquals(expected, CreditAccount.clamp(CreditAccount.INITIAL_SCORE + creditLogMapper.sumDelta(userId)));
        assertEquals(expected, creditService.scoreOf(userId));
    }

    private TransactionTemplate repeatableRead() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction;
    }

    private <T> List<T> runWithOldSnapshots(Supplier<T> first, Supplier<T> second) throws Exception {
        var ready = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<T> firstResult = executor.submit(() -> runAfterSnapshot(ready, first));
            Future<T> secondResult = executor.submit(() -> runAfterSnapshot(ready, second));
            return List.of(firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS), "测试事务未退出");
        }
    }

    private <T> T runAfterSnapshot(CyclicBarrier ready, Supplier<T> action) {
        return repeatableRead().execute(status -> {
            creditLogMapper.sumDelta(userId);
            assertDoesNotThrow(() -> {
                ready.await(10, TimeUnit.SECONDS);
            });
            return action.get();
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
