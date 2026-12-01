package com.wyc.demo03.task;

import com.wyc.demo03.service.LoginAttemptService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class LoginAttemptCleanupJob {

    private final LoginAttemptService loginAttemptService;

    @Scheduled(fixedDelay = 60_000)
    public void cleanup() {
        try {
            loginAttemptService.cleanupExpiredAttempts();
        } catch (RuntimeException e) {
            log.error("登录失败记录清理异常，将在下一轮重试", e);
        }
    }
}
