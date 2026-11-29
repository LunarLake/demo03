package com.wyc.demo03.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 管理员拦截器：仅 ADMIN 角色可访问审批管理、控制台总览、系统日志等路径。
 */
@Component
public class AdminInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String role = (String) request.getSession().getAttribute("role");
        if (!RoleConstant.ADMIN.equals(role)) {
            if (ApiResponse.matches(request)) {
                ApiResponse.writeError(response, HttpServletResponse.SC_FORBIDDEN, "当前账号没有管理员权限");
            } else {
                response.sendRedirect("/");
            }
            return false;
        }
        return true;
    }
}
