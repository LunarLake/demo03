package com.wyc.demo03.controller;

import com.wyc.demo03.common.ApiResponse;
import com.wyc.demo03.common.SlotConflictException;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.service.AppealReplacementAvailability;
import com.wyc.demo03.service.AppealService;
import com.wyc.demo03.service.MeetingRoomService;
import jakarta.servlet.http.HttpSession;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 申诉提交、复核及替代预约安排。
 */
@Controller
public class AppealController {

    private final AppealService appealService;
    private final Clock clock;
    private final MeetingRoomService roomService;
    private final AppealReplacementAvailability replacementAvailability;

    public AppealController(AppealService appealService, Clock clock, MeetingRoomService roomService,
                            AppealReplacementAvailability replacementAvailability) {
        this.appealService = appealService;
        this.clock = clock;
        this.roomService = roomService;
        this.replacementAvailability = replacementAvailability;
    }

    @GetMapping("/appeal")
    public String list(Model model, HttpSession session) {
        Long userId = (Long) session.getAttribute("Id");
        model.addAttribute("appeals", appealService.listMine(userId));
        return "appeal";
    }

    @GetMapping("/appeal/new")
    public String form(@RequestParam(defaultValue = "RESERVATION") String type,
                       @RequestParam Long targetId,
                       Model model) {
        model.addAttribute("type", type);
        model.addAttribute("targetId", targetId);
        return "appeal-new";
    }

    @PostMapping("/appeal/submit")
    public String submit(@RequestParam String type,
                         @RequestParam Long targetId,
                         @RequestParam String reason,
                         @RequestParam(required = false) String evidence,
                         HttpSession session,
                         RedirectAttributes ra) {
        Long userId = (Long) session.getAttribute("Id");
        try {
            Appeal.TargetType targetType = Appeal.TargetType.valueOf(type);
            appealService.submit(userId, targetType, targetId, reason, evidence);
            ra.addFlashAttribute("info", "申诉已提交，我们将在 3 个工作日内给出书面结论");
            ra.addFlashAttribute("infoType", "success");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            showFailure(ra, ex.getMessage());
        }
        return "redirect:/appeal";
    }

    @GetMapping("/appeal/review")
    public String review(Model model) {
        model.addAttribute("pending", appealService.listPending());
        model.addAttribute("decided", appealService.listDecided());
        model.addAttribute("replacementRooms", roomService.list());
        model.addAttribute("replacementDates", replacementAvailability.dateRange());
        model.addAttribute("overdue", appealService.countOverdue(LocalDateTime.now(clock)));
        return "appeal-review";
    }

    @GetMapping("/api/admin/appeal/replacement-availability")
    @ResponseBody
    public ApiResponse<AppealReplacementAvailability.Availability> replacementAvailability(
            @RequestParam Long appealId,
            @RequestParam Long roomId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        try {
            return ApiResponse.ok(replacementAvailability.forRoom(appealId, roomId, date));
        } catch (IllegalArgumentException ex) {
            return ApiResponse.fail(ex.getMessage());
        }
    }

    @PostMapping("/appeal/decide")
    public String decide(@RequestParam Long id,
                         @RequestParam String status,
                         @RequestParam(required = false) String note,
                         @RequestParam(required = false) Long replacementRoomId,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                         LocalDateTime replacementStart,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                         LocalDateTime replacementEnd,
                         HttpSession session,
                         RedirectAttributes ra) {
        Long reviewerId = (Long) session.getAttribute("Id");
        try {
            Appeal.Status decision = Appeal.Status.valueOf(status);
            if (replacementRoomId == null && replacementStart == null && replacementEnd == null) {
                appealService.decide(id, reviewerId, decision, note);
            } else {
                appealService.decide(id, reviewerId, decision, note,
                        new AppealService.Replacement(replacementRoomId, replacementStart, replacementEnd));
            }
            ra.addFlashAttribute("info", "复核结论已记录");
            ra.addFlashAttribute("infoType", "success");
        } catch (SlotConflictException ex) {
            showFailure(ra, "替代时段刚被其他人占用，请另选时段");
            preserveReview(ra, id, status, note, replacementRoomId, replacementStart);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            showFailure(ra, ex.getMessage());
            preserveReview(ra, id, status, note, replacementRoomId, replacementStart);
        }
        return "redirect:/appeal/review";
    }

    private void preserveReview(RedirectAttributes ra, Long id, String status, String note,
                                Long roomId, LocalDateTime start) {
        ra.addFlashAttribute("failedAppealId", id);
        ra.addFlashAttribute("failedAppealStatus", status);
        ra.addFlashAttribute("failedAppealNote", note);
        ra.addFlashAttribute("failedReplacementRoomId", roomId);
        if (start != null) {
            ra.addFlashAttribute("failedReplacementDate", start.toLocalDate());
        }
    }

    private void showFailure(RedirectAttributes ra, String message) {
        ra.addFlashAttribute("info", message);
        ra.addFlashAttribute("infoType", "danger");
    }
}
