package com.wyc.demo03.service;

import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoginAttemptServiceTest {

    private static final String USERNAME = "user1";
    private static final String IP = "192.0.2.1";
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 12, 0);

    private final MutableClock clock = MutableClock.at(START);
    private final LoginAttemptService service = new LoginAttemptService(clock);

    @Test
    void blocksOnFifthFailure() {
        assertFalse(service.isBlocked(USERNAME, IP));
        recordFailures(4);
        assertFalse(service.isBlocked(USERNAME, IP));
        service.recordFailure(USERNAME, IP);
        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void countsPerUsernameAndIpWithoutNormalizingUsername() {
        recordFailures(5);

        assertTrue(service.isBlocked(USERNAME, IP));
        assertFalse(service.isBlocked(USERNAME, "192.0.2.2"));
        assertFalse(service.isBlocked("user2", IP));
        assertFalse(service.isBlocked("User1", IP));
        assertFalse(service.isBlocked(" user1 ", IP));
    }

    @Test
    void successfulLoginResetsCounter() {
        recordFailures(4);
        service.reset(USERNAME, IP);

        recordFailures(4);
        assertFalse(service.isBlocked(USERNAME, IP));
        service.recordFailure(USERNAME, IP);
        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void failureJustBeforeIdleLimitCountsFromLastFailure() {
        service.recordFailure(USERNAME, IP);
        clock.plusMinutes(14);
        recordFailures(3);
        clock.set(START.plusMinutes(29).minusNanos(1));

        service.recordFailure(USERNAME, IP);
        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void failureAtIdleLimitStartsNewCounterWithoutPriorRead() {
        recordFailures(4);
        clock.plusMinutes(15);

        recordFailures(4);
        assertFalse(service.isBlocked(USERNAME, IP));
        service.recordFailure(USERNAME, IP);
        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void readsClearExpiredPartialCounters() {
        recordFailures(4);
        clock.plusMinutes(15);

        assertFalse(service.isBlocked(USERNAME, IP));
        assertEquals(0, storedAttempts());
    }

    @Test
    void lockedFailuresPreserveOriginalDeadline() {
        recordFailures(5);
        clock.plusMinutes(10);
        recordFailures(2);
        clock.set(START.plusMinutes(15).minusNanos(1));
        assertTrue(service.isBlocked(USERNAME, IP));

        clock.set(START.plusMinutes(15));
        assertFalse(service.isBlocked(USERNAME, IP));
        recordFailures(4);
        assertFalse(service.isBlocked(USERNAME, IP));
        service.recordFailure(USERNAME, IP);
        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void concurrentFailuresLeaveTheKeyLocked() throws Exception {
        recordFailures(4);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Void> recordFailure = () -> {
            start.await(5, SECONDS);
            service.recordFailure(USERNAME, IP);
            return null;
        };

        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Void> first = workers.submit(recordFailure);
            Future<Void> second = workers.submit(recordFailure);
            first.get(5, SECONDS);
            second.get(5, SECONDS);
        } finally {
            workers.shutdownNow();
        }

        assertTrue(service.isBlocked(USERNAME, IP));
    }

    @Test
    void cleanupReclaimsUnvisitedExpiredCountersAndLocks() {
        recordFailures(4);
        for (int i = 0; i < 5; i++) {
            service.recordFailure("locked", IP);
        }
        clock.plusMinutes(14);
        service.recordFailure("active", IP);
        clock.plusMinutes(1);

        service.cleanupExpiredAttempts();

        assertEquals(1, storedAttempts());
        for (int i = 0; i < 4; i++) {
            service.recordFailure("active", IP);
        }
        assertTrue(service.isBlocked("active", IP));
    }

    @Test
    void cleanupKeepsFailureRecordedAfterItReadsExpiredRecord() throws Exception {
        Clock cleanupClock = mock(Clock.class);
        Instant initial = clock.instant();
        Instant expiry = initial.plusSeconds(15 * 60);
        CountDownLatch cleanupCheckingExpiry = new CountDownLatch(1);
        CountDownLatch newFailureRecorded = new CountDownLatch(1);
        when(cleanupClock.instant())
                .thenReturn(initial)
                .thenAnswer(invocation -> {
                    cleanupCheckingExpiry.countDown();
                    assertTrue(newFailureRecorded.await(5, SECONDS));
                    return expiry;
                })
                .thenReturn(expiry);
        LoginAttemptService cleanupService = new LoginAttemptService(cleanupClock);
        cleanupService.recordFailure(USERNAME, IP);

        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<?> cleanup = worker.submit(cleanupService::cleanupExpiredAttempts);
            try {
                assertTrue(cleanupCheckingExpiry.await(5, SECONDS));
                cleanupService.recordFailure(USERNAME, IP);
            } finally {
                newFailureRecorded.countDown();
            }
            cleanup.get(5, SECONDS);
        } finally {
            worker.shutdownNow();
        }

        for (int i = 0; i < 4; i++) {
            cleanupService.recordFailure(USERNAME, IP);
        }
        assertTrue(cleanupService.isBlocked(USERNAME, IP));
    }

    private void recordFailures(int count) {
        for (int i = 0; i < count; i++) {
            service.recordFailure(USERNAME, IP);
        }
    }

    private int storedAttempts() {
        return ((Map<?, ?>) ReflectionTestUtils.getField(service, "attempts")).size();
    }
}
