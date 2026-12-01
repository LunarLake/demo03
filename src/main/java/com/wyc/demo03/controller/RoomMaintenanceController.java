package com.wyc.demo03.controller;

import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.RoomMaintenanceService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDateTime;
import java.util.List;

@Controller
@RequestMapping("/admin/room-maintenance")
@RequiredArgsConstructor
public class RoomMaintenanceController {
    private final RoomMaintenanceService maintenance;
    private final MeetingRoomService rooms;

    @GetMapping
    public String list(Model model) {
        List<MeetingRoom> allRooms = rooms.list();
        model.addAttribute("rooms", allRooms);
        model.addAttribute("legacyMaintenanceRooms", allRooms.stream()
                .filter(room -> Integer.valueOf(1).equals(room.getRoomStatus()))
                .toList());
        model.addAttribute("maintenanceWindows", maintenance.upcoming());
        return "room-maintenance";
    }

    @PostMapping
    public String schedule(@RequestParam Long roomId,
                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
                           @RequestParam String reason, HttpSession session, RedirectAttributes flash) {
        try {
            List<Reservation> conflicts = maintenance.schedule(roomId, startTime, endTime, reason,
                    (Long) session.getAttribute("Id"));
            if (conflicts.isEmpty()) {
                feedback(flash, true, "维护时段已设置");
            } else {
                feedback(flash, false, "该时段存在预约，请处理下列冲突后再保存");
                flash.addFlashAttribute("conflicts", conflicts);
            }
        } catch (IllegalArgumentException | IllegalStateException ex) {
            feedback(flash, false, ex.getMessage());
        }
        return "redirect:/admin/room-maintenance";
    }

    @PostMapping("/remove")
    public String remove(@RequestParam Long id, RedirectAttributes flash) {
        boolean removed = maintenance.remove(id);
        feedback(flash, removed, removed ? "维护时段已移除" : "该维护安排已不存在");
        return "redirect:/admin/room-maintenance";
    }

    @PostMapping("/end-legacy")
    public String endLegacy(@RequestParam Long roomId, RedirectAttributes flash) {
        boolean ended = maintenance.endLegacyMaintenance(roomId);
        feedback(flash, ended, ended ? "旧版维护已结束" : "该会议室已无旧版维护");
        return "redirect:/admin/room-maintenance";
    }

    private void feedback(RedirectAttributes flash, boolean success, String message) {
        flash.addFlashAttribute("info", message);
        flash.addFlashAttribute("infoType", success ? "success" : "danger");
    }
}
