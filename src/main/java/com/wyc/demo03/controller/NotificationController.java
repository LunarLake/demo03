package com.wyc.demo03.controller;

import com.wyc.demo03.common.ApiResponse;
import com.wyc.demo03.entity.Notification;
import com.wyc.demo03.service.NotificationService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.IOException;
import java.util.List;

@Controller
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService notifications;

    @GetMapping("/notifications")
    public String history(@RequestParam(defaultValue = "1") int page,
                          HttpSession session, HttpServletResponse response, Model model) {
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("notificationPage", true);
        model.addAttribute("noticePage", notifications.history((Long) session.getAttribute("Id"), page));
        return "notifications";
    }

    @GetMapping("/notifications/{id}")
    public String detail(@PathVariable Long id, HttpSession session, HttpServletResponse response, Model model)
            throws IOException {
        response.setHeader("Cache-Control", "no-store");
        Notification notice = notifications.findOwnedNotice((Long) session.getAttribute("Id"), id);
        if (notice == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        model.addAttribute("notificationPage", true);
        model.addAttribute("notice", notice);
        return "notification-detail";
    }

    @ResponseBody
    @GetMapping("/api/notifications/unread")
    public ApiResponse<List<NotificationService.Notice>> unread(HttpSession session, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return ApiResponse.ok(notifications.unread((Long) session.getAttribute("Id")));
    }

    @ResponseBody
    @PostMapping("/api/notifications/read")
    public ApiResponse<Void> markRead(@RequestParam List<Long> ids, HttpSession session) {
        try {
            notifications.markRead((Long) session.getAttribute("Id"), ids);
            return ApiResponse.ok(null);
        } catch (IllegalArgumentException ex) {
            return ApiResponse.fail(ex.getMessage());
        }
    }
}
