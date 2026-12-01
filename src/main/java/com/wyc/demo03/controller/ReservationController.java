package com.wyc.demo03.controller;

import com.wyc.demo03.common.ApiResponse;
import com.wyc.demo03.common.Pagination;
import com.wyc.demo03.config.SlotProperties;
import com.wyc.demo03.common.SlotConflictException;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.service.AccessService;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.RoomBoardService;
import com.wyc.demo03.service.RuleConfigService;
import com.wyc.demo03.service.ReservationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 预约控制器：申请 / 审批 / 签到 / 取消 / 日程数据。
 *
 * <p>v2 起失败原因不再用一串 switch 映射成硬编码文案 —— 规则引擎与时段校验
 * 已经给出面向用户的中文说明（{@code SubmitResult.message}），控制器直接展示，
 * 避免同一类错误在 Service 与 Controller 各写一套措辞。
 */
@Controller
public class ReservationController {

    private final ReservationService reservationService;
    private final MeetingRoomService meetingRoomService;
    private final AccessService accessService;
    private final RoomBoardService roomBoardService;
    private final RuleConfigService ruleConfigService;
    private final SlotProperties slotProperties;
    private final Clock clock;

    public ReservationController(ReservationService reservationService,
                                 MeetingRoomService meetingRoomService,
                                 AccessService accessService,
                                 RoomBoardService roomBoardService,
                                 RuleConfigService ruleConfigService,
                                 SlotProperties slotProperties,
                                 Clock clock) {
        this.reservationService = reservationService;
        this.meetingRoomService = meetingRoomService;
        this.accessService = accessService;
        this.roomBoardService = roomBoardService;
        this.ruleConfigService = ruleConfigService;
        this.slotProperties = slotProperties;
        this.clock = clock;
    }

    /**
     * 把签到策略告诉页面。
     *
     * <p>只下发窗口长度。<b>签到码本身从不下发</b> —— 它是「人到现场」的凭证，
     * 一旦能在网页上看到，学生坐在宿舍就能签到，整条门禁逻辑就失去意义。
     * 码的展示位置只有两处：门禁 OLED 屏，以及无设备（{@code mode=log}）时的服务端日志。
     */
    private void exposeCheckinPolicy(Model model) {
        model.addAttribute("checkinWindowMinutes", slotProperties.getCheckinWindowMinutes());
    }

    // ====================================================================
    // 排期板
    // ====================================================================
    /**
     * 预约主界面：2 个房间 × 56 个单元一次取全。
     *
     * @param date 为空表示今天
     */
    @GetMapping("/reservation/board")
    public String board(@RequestParam(required = false) String date,
                        @RequestParam(required = false) Long roomId,
                        Model model, HttpSession session) {
        LocalDate day = parseDate(date);
        model.addAttribute("date", day.toString());
        model.addAttribute("today", LocalDate.now(clock).equals(day));
        model.addAttribute("prevDate", day.minusDays(1).toString());
        model.addAttribute("nextDate", day.plusDays(1).toString());
        // 从会议室卡片进入时带上目标房间，前端据此滚动定位并高亮该行
        model.addAttribute("focusRoomId", roomId);
        return "board";
    }

    /** 排期板数据。所有房间所有单元一次返回，前端只渲染。 */
    @ResponseBody
    @GetMapping("/api/room-board")
    public ApiResponse<RoomBoardService.Board> roomBoard(@RequestParam(required = false) String date,
                                                         HttpSession session) {
        Long userId = (Long) session.getAttribute("Id");
        String role = (String) session.getAttribute("role");
        // 传 role 是为了让教师看到"可覆盖"的格子；学生仍看到不可点的已占用
        return ApiResponse.ok(roomBoardService.build(parseDate(date), userId, role));
    }

    /**
     * 排期板提交入口（JSON）。
     *
     * <p>与 {@link #apply} 共用同一个 Service 判断，只是返回结构不同：
     * 表单提交要重定向 + flash，排期板要就地显示失败原因而不刷新页面。
     * 不复用表单端点是为了不让前端去猜"重定向后的页面里哪句话是错误"。
     */
    @ResponseBody
    @PostMapping("/api/reservation/apply")
    public ApiResponse<Map<String, Object>> applyApi(@Valid Reservation form, BindingResult bindingResult,
                                                     @RequestParam(defaultValue = "false") boolean overrideConfirmed,
                                                     @RequestParam(required = false) String overrideReason,
                                                     HttpSession session) {
        if (bindingResult.hasErrors()) {
            return ApiResponse.fail("请填写完整的预约信息");
        }
        Long userId = (Long) session.getAttribute("Id");
        String role = (String) session.getAttribute("role");
        ReservationService.SubmitResult result;
        try {
            result = overrideConfirmed
                    ? reservationService.submit(form, userId, role, true, overrideReason)
                    : reservationService.submit(form, userId, role);
        } catch (SlotConflictException ex) {
            // 唯一键仲裁失败：事务已回滚，这里只负责把原因说清楚
            return ApiResponse.fail("该时段刚被其他人占用，请重新选择");
        } catch (IllegalStateException ex) {
            return ApiResponse.fail(ex.getMessage());
        }
        if (!result.accepted()) {
            return ApiResponse.fail(result.message());
        }
        Map<String, Object> data = new java.util.HashMap<>();
        data.put("reservationId", result.reservationId());
        data.put("status", result.status() == null ? null : result.status().name());
        // 刻意不返回签到码：它会进入浏览器 DevTools，等于把到场凭证放到网上
        data.put("message", result.message());
        return ApiResponse.ok(data);
    }

    private LocalDate parseDate(String date) {
        if (date != null && !date.isBlank()) {
            try {
                return LocalDate.parse(date);
            } catch (java.time.format.DateTimeParseException ignored) {
                // 错误日期回到当前业务日。
            }
        }
        return LocalDate.now(clock);
    }

    // ====================================================================
    // 提交申请
    // ====================================================================
    @PostMapping("/reservation/apply")
    public String apply(@Valid Reservation reservation, BindingResult bindingResult,
                        HttpSession session, RedirectAttributes ra) {
        if (bindingResult.hasErrors()) {
            return fail(ra, "请填写完整的预约信息！", "/reservation/board");
        }

        Long userId = (Long) session.getAttribute("Id");
        String role = (String) session.getAttribute("role");

        ReservationService.SubmitResult result;
        try {
            result = reservationService.submit(reservation, userId, role);
        } catch (SlotConflictException ex) {
            return fail(ra, "该时段刚被其他人占用，请回到排期板重新选择", "/reservation/board");
        }
        if (!result.accepted()) {
            return fail(ra, result.message(), "/reservation/board");
        }

        ra.addFlashAttribute("infoType", "success");
        if (result.approvedImmediately()) {
            // 签到码是「到场凭证」，任何网页都不展示，只在门禁屏幕（或 log 模式的服务端日志）出现
            ra.addFlashAttribute("info",
                    "预约已生效。签到码将在预约开始后显示在门禁屏幕上，请在开始后 "
                            + slotProperties.getCheckinWindowMinutes() + " 分钟内在现场查看并签到。");
        } else {
            ra.addFlashAttribute("info", "申请已提交（" + result.message() + "），等待管理员审核");
        }
        return "redirect:/my-reservations";
    }

    // ====================================================================
    // 我的预约
    // ====================================================================
    @GetMapping("/my-reservations")
    public String myReservations(@RequestParam(defaultValue = "1") int page,
                                 @RequestParam(defaultValue = "10") int size,
                                 @RequestParam(required = false) Integer status,
                                 Model model, HttpSession session) {
        Long userId = (Long) session.getAttribute("Id");
        model.addAttribute("reservationPage", reservationService.findByUserIdWithRoomPage(
                Pagination.bounded(page, size),
                userId, status));
        model.addAttribute("status", status);
        model.addAttribute("viewNow", LocalDateTime.now(clock));
        model.addAttribute("checkinPolicy", slotProperties);
        exposeCheckinPolicy(model);
        return "my-reservations";
    }

    // ====================================================================
    // 审批（管理员）
    // ====================================================================
    @GetMapping("/reservation/approve-list")
    public String approveList(Model model) {
        int dueHours = ruleConfigService.currentParams().manualReviewDueHours();
        model.addAttribute("approvals", reservationService.findApprovals());
        model.addAttribute("recentUsedReservations", reservationService.findRecentUsedReservations());
        model.addAttribute("upcomingManagedReservations", reservationService.findUpcomingManagedReservations());
        model.addAttribute("overdue", reservationService.countPendingOverdue(dueHours));
        model.addAttribute("dueHours", dueHours);
        exposeCheckinPolicy(model);
        return "approve-list";
    }

    @PostMapping("/reservation/approve")
    public String approve(Long id, HttpSession session, RedirectAttributes ra) {
        Long adminId = (Long) session.getAttribute("Id");
        try {
            ReservationService.ApproveResult result = reservationService.approve(id, adminId);
            if (!result.ok()) {
                return fail(ra, result.message(), "/reservation/approve-list");
            }
            ra.addFlashAttribute("info", "审批通过。签到码已签发，将在签到时段显示在门禁屏幕上。");
            ra.addFlashAttribute("infoType", "success");
        } catch (SlotConflictException e) {
            // 状态变更已随事务一起回滚，申请仍是待审批
            return fail(ra, "该时段已被其他预约占用，本次批准未生效，请让申请人重选时段",
                    "/reservation/approve-list");
        }
        return "redirect:/reservation/approve-list";
    }

    @PostMapping("/reservation/reject")
    public String reject(Long id, String reason, HttpSession session, RedirectAttributes ra) {
        // 长度前置校验：不必等进入事务再抛，页面能立刻拿到提示
        if (reason != null && reason.length() > 200) {
            return fail(ra, "拒绝原因不能超过200字", "/reservation/approve-list");
        }
        Long adminId = (Long) session.getAttribute("Id");
        try {
            reservationService.reject(id, reason, adminId);
            ra.addFlashAttribute("info", "已拒绝该预约申请");
            ra.addFlashAttribute("infoType", "success");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return fail(ra, ex.getMessage(), "/reservation/approve-list");
        }
        return "redirect:/reservation/approve-list";
    }

    // ====================================================================
    // 预约页与日程数据
    // ====================================================================
    /**
     * 旧的分房间预约页已由排期板取代（P6-T02）。
     *
     * <p>保留这条路由做重定向，是为了不让收藏夹里的旧链接 404；
     * 直接删掉会得到一个白页 404，用户不知道去哪里预约。
     */
    @GetMapping("/reservation/new")
    public String newReservation(@RequestParam(required = false) Long roomId) {
        return "redirect:/reservation/board";
    }

    /**
     * 排期数据。
     *
     * <p>已删除旧的 {@code /api/room-schedule}：它随 {@code reservation-new.js} 一起废弃，
     * 但仍在返回 {@code u.name}（其他人的姓名）与角色，任何登录用户都能枚举
     * "某房间某天谁订了"。排期板的 {@code /api/room-board} 只回状态与提示，不含他人姓名。
     */

    // ====================================================================
    // 签到
    // ====================================================================
    @GetMapping("/reservation/check-in/{id}")
    public String checkIn(@PathVariable Long id, Model model) {
        model.addAttribute("reservationId", id);
        model.addAttribute("checkInFinished", false);
        exposeCheckinPolicy(model);
        return "check-in";
    }

    @PostMapping("/reservation/check-in-action")
    public String checkInAction(Long reservationId, String code,
                                HttpServletRequest request, HttpSession session, Model model) {
        Long userId = (Long) session.getAttribute("Id");
        String result = reservationService.checkIn(reservationId, userId, code, request.getRemoteAddr());

        // 签到事务已经提交，现在才允许下发开锁指令（BUG-004）。
        // 开门失败/异常一律不影响签到结果，只是提示不同。
        String doorMessage = null;
        if ("success".equals(result)) {
            doorMessage = openDoorAfterCheckIn(reservationId, userId, request.getRemoteAddr());
        }

        model.addAttribute("reservationId", reservationId);
        boolean finished = "success".equals(result)
                || "already_checked_in".equals(result) || "expired".equals(result)
                || "too_many_attempts".equals(result) || "error".equals(result);
        model.addAttribute("checkInFinished", finished);
        exposeCheckinPolicy(model);
        model.addAttribute("infoType", "success".equals(result) ? "success" : "danger");
        model.addAttribute("info", switch (result) {
            case "success" -> "签到成功！" + doorMessage;
            case "wrong_code" -> "签到码错误！";
            case "too_many_attempts" -> "签到码错误次数过多，本次签到已锁定，请联系管理员！";
            case "too_early" -> "尚未到签到时间（签到从预约开始时刻起开放）。";
            case "expired" -> "签到已截止，未签到的预约将按爽约处理。";
            case "already_checked_in" -> "已签到，无需重复签到。";
            default -> "签到失败！";
        });
        return "check-in";
    }

    /**
     * 首次开门：把投递和回执结果一起告知用户，签到结果已提交。
     */
    private String openDoorAfterCheckIn(Long reservationId, Long userId, String ip) {
        try {
            AccessService.UnlockResult result = accessService.openAfterCheckIn(reservationId, userId, ip);
            return result.message();
        } catch (RuntimeException e) {
            return "门禁暂时无法确认开门结果，请联系管理员。";
        }
    }

    /**
     * 已签到预约再次开门。
     *
     * <p>不要求在门外再输一次签到码 —— 文档 3.2.3 明确"再次认证申请开门，不要求重复首次签到"，
     * 但每次都重新校验账号、归属、状态与有效时段。
     */
    @PostMapping("/reservation/open-door/{id}")
    public String openDoor(@PathVariable Long id, HttpServletRequest request, HttpSession session,
                           RedirectAttributes ra) {
        Long userId = (Long) session.getAttribute("Id");
        AccessService.UnlockResult result = accessService.reopen(id, userId, request.getRemoteAddr());
        String infoType = !result.granted() ? "danger" : switch (result.commandStatus()) {
            case "ACKED", "SIMULATED" -> "success";
            case "SENT" -> "info";
            default -> "warning";
        };
        ra.addFlashAttribute("infoType", infoType);
        ra.addFlashAttribute("info", result.message());
        return "redirect:/my-reservations";
    }

    // ====================================================================
    // 取消 / 详情
    // ====================================================================
    @PostMapping("/reservation/cancel/{id}")
    public String cancel(@PathVariable Long id, HttpSession session, RedirectAttributes ra) {
        Long userId = (Long) session.getAttribute("Id");
        String result = reservationService.cancel(id, userId);

        ra.addFlashAttribute("infoType", "success".equals(result) ? "success" : "danger");
        ra.addFlashAttribute("info", switch (result) {
            case "success" -> "预约已取消";
            case "not_owner" -> "无权取消该预约";
            case "already_started" -> "预约已开始，无法取消；未签到将按爽约处理";
            case "invalid_status" -> "该预约当前状态无法取消";
            case "status_changed" -> "预约状态已变化，请刷新后重试";
            default -> "取消失败";
        });
        return "redirect:/my-reservations";
    }

    @PostMapping("/reservation/admin-cancel")
    public String adminCancel(@RequestParam Long id, @RequestParam String reason,
                              HttpSession session, RedirectAttributes ra) {
        try {
            reservationService.cancelAsAdmin(id, (Long) session.getAttribute("Id"), reason);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return fail(ra, ex.getMessage(), "/reservation/detail/" + id);
        }
        ra.addFlashAttribute("infoType", "success");
        ra.addFlashAttribute("info", "预约已取消");
        return "redirect:/reservation/detail/" + id;
    }

    @GetMapping("/reservation/detail/{id}")
    public String detail(@PathVariable Long id, Model model) {
        Map<String, Object> detail = reservationService.findDetailById(id);
        if (detail == null) {
            return "redirect:/reservation/approve-list";
        }
        model.addAttribute("detail", detail);
        model.addAttribute("viewNow", LocalDateTime.now(clock));
        model.addAttribute("accessLogs", accessService.recentLogs(id));
        model.addAttribute("deviceCommands", accessService.recentCommands(id));
        exposeCheckinPolicy(model);
        return "reservation-detail";
    }

    /**
     * 管理员手工认定扣分（一期无传感器的补偿手段，见计划 Q1）。
     *
     * @param type OVERTIME=超时占用（−5），VIOLATION=违规使用（−20）
     */
    @PostMapping("/reservation/penalty")
    public String penalty(@RequestParam Long id,
                          @RequestParam String type,
                          @RequestParam(required = false) String note,
                          HttpSession session,
                          RedirectAttributes ra) {
        Long adminId = (Long) session.getAttribute("Id");
        try {
            if ("OVERTIME".equals(type)) {
                reservationService.markOvertimeOccupancy(id, adminId, note);
            } else if ("VIOLATION".equals(type)) {
                reservationService.markViolation(id, adminId, note);
            } else {
                throw new IllegalArgumentException("未知的认定类型：" + type);
            }
            ra.addFlashAttribute("info", "已记录认定并写入信用流水");
            ra.addFlashAttribute("infoType", "success");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return fail(ra, ex.getMessage(), "/reservation/detail/" + id);
        }
        return "redirect:/reservation/detail/" + id;
    }

    private String fail(RedirectAttributes ra, String message, String location) {
        ra.addFlashAttribute("info", message);
        ra.addFlashAttribute("infoType", "danger");
        return "redirect:" + location;
    }
}
