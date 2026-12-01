package com.wyc.demo03.common;

import com.wyc.demo03.domain.ReservationPolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class PersonalCreditAppealInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String role = (String) request.getSession().getAttribute("role");
        if (ReservationPolicy.canUsePersonalCreditAndAppeals(role)) {
            return true;
        }
        response.sendError(HttpServletResponse.SC_FORBIDDEN, "仅学生和教师可查看信用或提交个人申诉");
        return false;
    }
}
