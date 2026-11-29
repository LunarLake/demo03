package com.wyc.demo03.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class RoleInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String username = (String) request.getSession().getAttribute("username");
        if (username == null) {
            if (ApiResponse.matches(request)) {
                ApiResponse.writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "登录已失效，请重新登录后再试");
            } else {
                response.sendRedirect("/login");
            }
            return false;
        }
        return true;
    }
}
