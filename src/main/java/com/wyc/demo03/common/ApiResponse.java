package com.wyc.demo03.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 统一 API 响应信封：{ success, data, message }。
 * 所有 /api/* JSON 接口均使用此结构，前端据此区分业务成功与系统错误。
 */
public record ApiResponse<T>(boolean success, T data, String message) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, data, null);
    }

    public static <T> ApiResponse<T> fail(String message) {
        return new ApiResponse<>(false, null, message);
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    static boolean matches(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(java.util.Objects.toString(request.getContextPath(), "") + "/api/");
    }

    static void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        JSON.writeValue(response.getWriter(), fail(message));
    }
}
