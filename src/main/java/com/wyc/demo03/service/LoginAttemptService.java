package com.wyc.demo03.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 按用户名和 IP 记录登录失败。连续 15 分钟无失败后清零，第 5 次失败锁定 15 分钟。
 * 记录保存在单实例内存中，重启后清零。
 */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private static final int MAX_FAILURES = 5;
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    private static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private final Clock clock;
    private final ConcurrentMap<AttemptKey, AttemptRecord> attempts = new ConcurrentHashMap<>();

    private record AttemptKey(String username, String ip) {
    }

    private record AttemptRecord(int failures, Instant expiresAt) {

        boolean isLocked() {
            return failures >= MAX_FAILURES;
        }

        boolean isExpiredAt(Instant now) {
            return !now.isBefore(expiresAt);
        }
    }

    public boolean isBlocked(String username, String ip) {
        AttemptRecord active = attempts.computeIfPresent(new AttemptKey(username, ip),
                (key, record) -> record.isExpiredAt(clock.instant()) ? null : record);
        return active != null && active.isLocked();
    }

    public void recordFailure(String username, String ip) {
        attempts.compute(new AttemptKey(username, ip), (key, record) -> {
            Instant now = clock.instant();
            if (record == null || record.isExpiredAt(now)) {
                return new AttemptRecord(1, now.plus(FAILURE_WINDOW));
            }
            if (record.isLocked()) {
                return record;
            }
            int failures = record.failures() + 1;
            Duration duration = failures == MAX_FAILURES ? LOCK_DURATION : FAILURE_WINDOW;
            return new AttemptRecord(failures, now.plus(duration));
        });
    }

    /** 登录成功后清除该用户名和 IP 的失败记录。 */
    public void reset(String username, String ip) {
        attempts.remove(new AttemptKey(username, ip));
    }

    public void cleanupExpiredAttempts() {
        attempts.forEach((key, record) -> {
            if (record.isExpiredAt(clock.instant())) {
                // 只删除扫描时看到的记录，避免覆盖扫描后的失败更新。
                attempts.computeIfPresent(key, (ignored, current) -> current == record ? null : current);
            }
        });
    }
}
