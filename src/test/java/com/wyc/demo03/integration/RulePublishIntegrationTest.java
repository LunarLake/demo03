package com.wyc.demo03.integration;

import com.wyc.demo03.entity.RuleVersion;
import com.wyc.demo03.mapper.RuleVersionMapper;
import com.wyc.demo03.service.RuleConfigService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@ActiveProfiles({"local", "test"})
@SpringBootTest
class RulePublishIntegrationTest {

    @Autowired private RuleConfigService ruleConfigService;
    @Autowired private RuleVersionMapper ruleVersionMapper;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;

    @Test
    @Transactional
    @DisplayName("最后发布版尚未生效时，可从当前生效参数继续发布")
    void publishesFromEffectiveParametersUsingLatestVersionAsBase() {
        var initial = ruleConfigService.pageView();
        int base = initial.getLatestVersion() == null ? 0 : initial.getLatestVersion().getVersionNo();
        var futureVersion = new RuleVersion();
        futureVersion.setVersionNo(base + 1);
        futureVersion.setEffectiveFrom(LocalDateTime.now(clock).plusDays(1).withNano(0));
        futureVersion.setNote("今后生效的版本");
        ruleVersionMapper.insert(futureVersion);

        var page = ruleConfigService.pageView();
        assertEquals(initial.getEffectiveVersion(), page.getEffectiveVersion());
        assertEquals(futureVersion.getVersionNo(), page.getLatestVersion().getVersionNo());

        var published = ruleConfigService.publish(Map.of("AUTO_APPROVE_DAILY_LIMIT", "4"),
                adminId("admin01"), "按应用时间生效", page.getLatestVersion().getVersionNo());

        assertEquals(base + 2, published.getVersionNo());
        assertEquals(published.getId(), ruleConfigService.currentVersion().getId());
        assertEquals(4, ruleConfigService.currentParams().autoApproveDailyLimit());
    }

    @Test
    @DisplayName("两个管理员使用同一发布基准时，MySQL 唯一键只允许一个事务发布")
    void concurrentPublishAllowsOnlyOneWinner() throws Exception {
        Integer latest = ruleVersionMapper.maxVersionNo();
        int base = latest == null ? 0 : latest;
        long firstAdmin = adminId("admin01");
        long secondAdmin = adminId("admin02");
        assertNotEquals(firstAdmin, secondAdmin);

        String note = "规则发布并发测试 " + UUID.randomUUID();
        CyclicBarrier snapshotsRead = new CyclicBarrier(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> publishOnSnapshot(firstAdmin, base, note, snapshotsRead));
            var second = workers.submit(() -> publishOnSnapshot(secondAdmin, base, note, snapshotsRead));
            int published = 0;
            for (Future<RuleVersion> attempt : List.of(first, second)) {
                try {
                    assertEquals(base + 1, attempt.get(15, SECONDS).getVersionNo());
                    published++;
                } catch (ExecutionException e) {
                    var rejected = assertInstanceOf(IllegalArgumentException.class, e.getCause());
                    assertInstanceOf(DuplicateKeyException.class, rejected.getCause());
                }
            }
            assertEquals(1, published);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM t_rule_version WHERE note = ?", Integer.class, note));
        } finally {
            workers.shutdownNow();
            for (Long id : jdbc.queryForList("SELECT id FROM t_rule_version WHERE note = ?", Long.class, note)) {
                jdbc.update("DELETE FROM t_audit_log WHERE rule_version_id = ? AND action = 'RULE_PUBLISH'", id);
                jdbc.update("DELETE FROM t_rule_config WHERE version_id = ?", id);
                ruleVersionMapper.deleteById(id);
            }
        }
    }

    private RuleVersion publishOnSnapshot(long administrator, int base, String note, CyclicBarrier snapshotsRead) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status -> {
            // 两个事务在发行新版本前读到同一快照，由唯一键决定只能有一个胜者。
            Integer latest = ruleVersionMapper.maxVersionNo();
            assertEquals(base, latest == null ? 0 : latest);
            try {
                snapshotsRead.await(5, SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new AssertionError(e);
            }
            return ruleConfigService.publish(Map.of(), administrator, note, base);
        });
    }

    private long adminId(String username) {
        return jdbc.queryForObject("SELECT id FROM t_user WHERE username = ? AND role = 'ADMIN'", Long.class, username);
    }
}
