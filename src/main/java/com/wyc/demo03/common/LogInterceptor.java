package com.wyc.demo03.common;

import com.wyc.demo03.entity.Log;
import com.wyc.demo03.service.LogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Clock;
import java.time.LocalDateTime;

@Component
public class LogInterceptor implements HandlerInterceptor {

    private final LogService logService;
    private final Clock clock;

    public LogInterceptor(LogService logService, Clock clock) {
        this.logService = logService;
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String username = (String) request.getSession().getAttribute("username");
        if (username == null) {
            username = "匿名";
        }

        Log sysLog = new Log();
        sysLog.setUsername(username);
        sysLog.setIp(request.getRemoteAddr());
        sysLog.setUrl(request.getRequestURI());
        sysLog.setTimestamp(LocalDateTime.now(clock).withNano(0));

        logService.saveAsync(sysLog);

        return true;
    }
}
